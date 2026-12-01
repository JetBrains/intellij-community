package com.intellij.tools.ide.starter.dockerized.ssh.utils

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText

/**
 * Generates a passphrase-less ed25519 key pair under [directory].
 *
 * The private half is handed to `ssh`; the public half is what a container lets in - baked into the image by
 * [SshDockerContainer], written into a running one by [com.intellij.tools.ide.starter.dockerized.ssh.SshHostedProject].
 */
fun generateSshKeyPair(directory: Path, name: String = "id_ed25519"): SshAuth.KeyBased {
  directory.createDirectories()
  val privateKey = directory.resolve(name)
  runSshCliProcess(listOf("ssh-keygen", "-t", "ed25519", "-N", "", "-C", "", "-q", "-f", privateKey.toString()))
  return SshAuth.KeyBased(privateKey = privateKey, authorizedPublicKey = directory.resolve("$name.pub").readText().trim())
}

/**
 * The commands that let [publicKey] into the `authorized_keys` of [user], with the ownership and modes sshd's
 * `StrictModes` insists on. The same steps either way: `RUN` lines of an image build, or a root script in a live container.
 */
internal fun authorizedKeysCommands(user: String, sshDirectory: String, publicKey: String): List<String> {
  // quoted, not interpolated: a key carries a comment, and a home directory or an account name can carry a space
  val directory = sshDirectory.quoteForShell()
  val authorizedKeys = "$sshDirectory/authorized_keys".quoteForShell()
  return listOf(
    "mkdir -p $directory",
    "printf '%s\\n' ${publicKey.quoteForShell()} >> $authorizedKeys",
    "chmod 700 $directory",
    "chmod 600 $authorizedKeys",
    // after the write, so the file it creates is covered too
    "chown -R ${user.quoteForShell()} $directory",
  )
}
