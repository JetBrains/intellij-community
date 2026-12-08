// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jps.model.serialization;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.util.EnvironmentUtil;
import com.intellij.util.SystemProperties;
import com.intellij.util.system.OS;
import org.jdom.Element;
import org.jdom.JDOMException;
import org.jdom.Namespace;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.intellij.openapi.util.text.StringUtil.isNotEmpty;
import static com.intellij.openapi.util.text.StringUtil.nullize;

@ApiStatus.Internal
public final class JpsMavenSettings {
  private static final Logger LOG = Logger.getInstance(JpsMavenSettings.class);
  private static final String REPOSITORY_PATH = "repository";
  private static final String M2_DIR = ".m2";
  private static final String CONF_DIR = "conf";
  private static final String SETTINGS_XML = "settings.xml";
  private static final String SETTINGS_SECURITY_XML = "settings-security.xml";

  // https://maven.apache.org/configure.html
  private static final String MAVEN_OPTS = "MAVEN_OPTS";
  // https://maven.apache.org/ref/4.0.0-rc-1/api/maven-api-core/apidocs/constant-values.html#org.apache.maven.api.Constants.MAVEN_REPO_LOCAL
  private static final String MAVEN_REPO_LOCAL = "maven.repo.local";

  // Maven encrypts the master password with the name of its 'settings.security' system property.
  private static final String MASTER_PASSWORD_PASSPHRASE = "settings.security";
  // The pattern of plexus-cipher: Maven decrypts the text in the braces and ignores the text around them.
  @SuppressWarnings("RegExpRedundantEscape")
  private static final Pattern ENCRYPTED_TEXT_PATTERN = Pattern.compile(".*?[^\\\\]?\\{(.*?[^\\\\])\\}.*");
  private static final Pattern NOT_BASE64_PATTERN = Pattern.compile("[^A-Za-z0-9+/]");
  private static final int SALT_SIZE = 8;
  private static final int KEY_SIZE = 16;
  private static final int IV_SIZE = 16;

  public static @NotNull Path getUserMavenSettingsXml() {
    return Path.of(SystemProperties.getUserHome(), M2_DIR, SETTINGS_XML);
  }

  /**
   * Returns the default location of the file that holds the Maven master password.
   */
  public static @NotNull Path getUserMavenSettingsSecurityXml() {
    return Path.of(SystemProperties.getUserHome(), M2_DIR, SETTINGS_SECURITY_XML);
  }

  public static @Nullable Path getGlobalMavenSettingsXml() {
    if (OS.CURRENT == OS.macOS) {
      var defaultBrewPath = Path.of("/opt/homebrew/Cellar/maven/Current/libexec", CONF_DIR, SETTINGS_XML);
      if (Files.exists(defaultBrewPath)) {
        LOG.debug("Maven home is read from HomeBrew: " + defaultBrewPath);
        return defaultBrewPath;
      }
    }

    if (OS.CURRENT == OS.Linux || OS.CURRENT == OS.macOS) {
      var defaultGlobalPath = Path.of("/usr/share/maven", CONF_DIR, SETTINGS_XML);
      if (Files.exists(defaultGlobalPath)) {
        LOG.debug("Maven home is read from the default global directory: " + defaultGlobalPath);
        return defaultGlobalPath;
      }
    }
    return null;
  }

  public static @NotNull String getMavenRepositoryPath() {
    var property = findMavenRepositoryProperty(EnvironmentUtil.getValue(MAVEN_OPTS));
    if (isNotEmpty(property)) {
      LOG.debug("Maven repository path is read from " + MAVEN_OPTS + " environment variable: " + property);
      return property;
    }

    try {
      var userSettingsFile = getUserMavenSettingsXml();
      var settingsFile = Files.exists(userSettingsFile) ? userSettingsFile : getGlobalMavenSettingsXml();

      if (settingsFile != null && Files.exists(settingsFile)) {
        var fromSettings = getRepositoryFromSettings(settingsFile);
        if (isNotEmpty(fromSettings)) {
          LOG.debug("Maven repository path is read from " + settingsFile + " - " + fromSettings);
          return fromSettings;
        }
      }
    }
    catch (Exception e) {
      LOG.warn("Cannot read Maven settings.xml", e);
    }

    return Path.of(SystemProperties.getUserHome(), M2_DIR, REPOSITORY_PATH).toString();
  }

  private static String findMavenRepositoryProperty(String mavenOpts) {
    if (mavenOpts == null) {
      return null;
    }

    // -Dmaven.repo.local=/path/to/repo     -> [1]:"maven.repo.local" [2]:"" [3]:"/path/to/repo"
    // -Dmaven.repo.local="/my custom/path" -> [1]:"maven.repo.local" [2]:"/my custom/path" [3]:""
    var propertyPattern = Pattern.compile("-D([^=\\s]+)(?:=(?:\"([^\"]+)\"|(\\S+)))?");
    var matcher = propertyPattern.matcher(mavenOpts);
    Map<String, String> properties = new HashMap<>();

    while (matcher.find()) {
      var key = matcher.group(1);
      var quotedValue = matcher.group(2);
      var unquotedValue = matcher.group(3);
      var value = quotedValue != null && !quotedValue.isEmpty() ? quotedValue : unquotedValue;
      properties.put(key, value);
    }

    return properties.get(MAVEN_REPO_LOCAL);
  }

  /**
   * Load remote repositories authentication settings from Maven's settings.xml.
   * A password that Maven 3 encrypted is decrypted with the master password of {@link #getUserMavenSettingsSecurityXml()}.
   *
   * @param globalMavenSettingsXml the global 'settings.xml' path (lower priority)
   * @param userMavenSettingsXml user's local 'settings.xml' path (higher priority)
   * @return Map of Remote Repository ID to Authentication Data elements.
   */
  public static @NotNull Map<String, RemoteRepositoryAuthentication> loadAuthenticationSettings(
    @Nullable Path globalMavenSettingsXml,
    @NotNull Path userMavenSettingsXml
  ) {
    return loadAuthenticationSettings(globalMavenSettingsXml, userMavenSettingsXml, getUserMavenSettingsSecurityXml());
  }

  /**
   * Does the same as {@link #loadAuthenticationSettings(Path, Path)}, with the given location of the Maven master password file.
   */
  @VisibleForTesting
  public static @NotNull Map<String, RemoteRepositoryAuthentication> loadAuthenticationSettings(
    @Nullable Path globalMavenSettingsXml,
    @NotNull Path userMavenSettingsXml,
    @NotNull Path mavenSettingsSecurityXml
  ) {
    var result = new HashMap<String, RemoteRepositoryAuthentication>();
    if (globalMavenSettingsXml != null) {
      loadAuthenticationFromSettings(globalMavenSettingsXml, result);
    }
    loadAuthenticationFromSettings(userMavenSettingsXml, result);
    decryptPasswords(result, mavenSettingsSecurityXml);
    return result;
  }

  public static @Nullable String getRepositoryFromSettings(@NotNull Path file) {
    Element settingsXmlRoot;
    try {
      settingsXmlRoot = JDOMUtil.load(file);
    }
    catch (JDOMException | IOException e) {
      return null;
    }

    var child = settingsXmlRoot.getChild("localRepository", null);
    if (child == null || isUnknownNamespace(child.getNamespace())) {
      return null;
    }
    return nullize(child.getText());
  }

  private static void loadAuthenticationFromSettings(Path settingsXml, Map<String, RemoteRepositoryAuthentication> output) {
    Element settingsXmlRoot;
    try {
      settingsXmlRoot = JDOMUtil.load(settingsXml);
    }
    catch (JDOMException | IOException ignored) {
      return;
    }

    var serversElement = settingsXmlRoot.getChild("servers", null);
    if (serversElement == null || isUnknownNamespace(serversElement.getNamespace())) {
      return;
    }

    for (var serverElement : serversElement.getChildren("server", null)) {
      var id = serverElement.getChildText("id", null);
      var username = serverElement.getChildText("username", null);
      var password = serverElement.getChildText("password", null);
      if (id != null && username != null && password != null) {
        output.put(id, new RemoteRepositoryAuthentication(username, password));
      }
    }
  }

  private static boolean isUnknownNamespace(@Nullable Namespace namespace) {
    //noinspection HttpUrlsUsage
    return namespace != null && isNotEmpty(namespace.getURI()) && !namespace.getURI().startsWith("http://maven.apache.org/SETTINGS/");
  }

  /**
   * Replaces each password that Maven 3 encrypted with its clear text. A password that cannot be decrypted stays as it is.
   */
  private static void decryptPasswords(Map<String, RemoteRepositoryAuthentication> authentication, Path settingsSecurityXml) {
    String masterPassword = null;
    for (Map.Entry<String, RemoteRepositoryAuthentication> entry : authentication.entrySet()) {
      String encrypted = findEncryptedText(entry.getValue().password);
      if (encrypted == null) {
        continue;
      }
      if (masterPassword == null) {
        masterPassword = loadMasterPassword(settingsSecurityXml);
        if (masterPassword == null) {
          LOG.warn("Cannot decrypt the passwords of Maven settings.xml: cannot read the master password from " + settingsSecurityXml);
          return;
        }
      }
      String password = decrypt(encrypted, masterPassword);
      if (password == null) {
        LOG.warn("Cannot decrypt the password of the server '" + entry.getKey() + "' of Maven settings.xml");
      }
      else {
        entry.setValue(new RemoteRepositoryAuthentication(entry.getValue().username, password));
      }
    }
  }

  private static @Nullable String findEncryptedText(String text) {
    Matcher matcher = ENCRYPTED_TEXT_PATTERN.matcher(text);
    return matcher.matches() || matcher.find() ? matcher.group(1) : null;
  }

  /**
   * Reads the master password as Maven 3 does. A {@code relocation} element names the file that holds the master password.
   * This method follows a relocation only when it is an absolute file path.
   */
  private static @Nullable String loadMasterPassword(Path settingsSecurityXml) {
    Set<Path> visitedFiles = new HashSet<>();
    Path file = settingsSecurityXml;
    while (file != null && visitedFiles.add(file)) {
      Element root;
      try {
        root = JDOMUtil.load(file);
      }
      catch (JDOMException | IOException e) {
        return null;
      }
      String relocation = root.getChildTextTrim("relocation", null);
      if (relocation == null) {
        String master = root.getChildTextTrim("master", null);
        if (master == null || master.isEmpty()) {
          return null;
        }
        String encrypted = findEncryptedText(master);
        return decrypt(encrypted != null ? encrypted : master, MASTER_PASSWORD_PASSPHRASE);
      }
      file = toAbsolutePath(relocation);
    }
    return null;
  }

  private static @Nullable Path toAbsolutePath(String path) {
    try {
      Path result = Path.of(path);
      return result.isAbsolute() ? result : null;
    }
    catch (InvalidPathException e) {
      return null;
    }
  }

  /**
   * Decrypts a text in the format of plexus-cipher, the library that Maven 3 uses. The text is Base64 of these parts in sequence:
   * the salt, one byte with the count of the filler bytes, the AES-128/CBC/PKCS5Padding ciphertext, the filler bytes.
   * The SHA-256 digest of the passphrase and the salt gives the key and the initialization vector.
   *
   * @return the clear text, or null when the decryption fails
   */
  private static @Nullable String decrypt(String encrypted, String passphrase) {
    byte[] data;
    try {
      // Maven ignores each character that is not in the Base64 alphabet, and the JDK decoder needs no padding characters.
      data = Base64.getDecoder().decode(NOT_BASE64_PATTERN.matcher(encrypted).replaceAll(""));
    }
    catch (IllegalArgumentException e) {
      return null;
    }

    int ciphertextOffset = SALT_SIZE + 1;
    if (data.length <= ciphertextOffset) {
      return null;
    }
    int fillerSize = data[SALT_SIZE];
    int ciphertextSize = data.length - ciphertextOffset - fillerSize;
    if (fillerSize < 0 || ciphertextSize <= 0) {
      return null;
    }

    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      digest.update(passphrase.getBytes(StandardCharsets.UTF_8));
      digest.update(data, 0, SALT_SIZE);
      byte[] keyAndIv = digest.digest();
      Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
      cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyAndIv, 0, KEY_SIZE, "AES"), new IvParameterSpec(keyAndIv, KEY_SIZE, IV_SIZE));
      return new String(cipher.doFinal(data, ciphertextOffset, ciphertextSize), StandardCharsets.UTF_8);
    }
    catch (GeneralSecurityException e) {
      return null;
    }
  }

  public static final class RemoteRepositoryAuthentication {
    public final String username;
    public final String password;

    public RemoteRepositoryAuthentication(String username, String password) {
      this.username = username;
      this.password = password;
    }
  }
}
