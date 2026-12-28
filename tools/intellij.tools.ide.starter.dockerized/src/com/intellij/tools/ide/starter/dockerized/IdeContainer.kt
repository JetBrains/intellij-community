package com.intellij.tools.ide.starter.dockerized

import com.intellij.ide.starter.ci.CIServer
import com.intellij.ide.starter.config.ConfigurationStorage
import com.intellij.ide.starter.config.DOCKER_TEST_MACHINE_HOST
import com.intellij.ide.starter.models.SystemBind
import com.intellij.ide.starter.runner.IDEHandle
import com.intellij.ide.starter.screenRecorder.FFMpegScreenRecorder
import com.intellij.openapi.util.SystemInfo
import com.sun.security.auth.module.UnixSystem
import org.intellij.lang.annotations.Language
import org.testcontainers.containers.BindMode
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.Network
import org.testcontainers.containers.SelinuxContext
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.ImageFromDockerfile
import org.testcontainers.utility.MountableFile
import java.nio.file.Path
import kotlin.io.path.pathString

/**
 * A local file or directory to place inside a container, and the path it takes there.
 *
 * Copied before the container's command runs, so it is there from the IDE's first instruction - and the container's own
 * from then on, not a live view of this machine's. See [ContainerConfig.filesToCopy] for when that is what you want.
 */
data class ContainerFile(val local: Path, val pathInContainer: String)

data class ContainerConfig(
  val portsToPopulate: List<Int>,
  val workingDir: String,
  val env: Map<String, String> = emptyMap(),
  val arguments: List<String> = emptyList(),
  val networkAlias: String? = null,
  val commonNetwork: Boolean = true,
  val isHeadless: Boolean = false,
  /**
   * Directories this machine and the container share, at the same path on both sides.
   *
   * The default for everything a dockerized run needs: reports, logs and the IDE's own files have to come back out, and a
   * test keeps reading and writing a project directory of this machine while the IDE runs in the container.
   */
  val extraBinds: List<SystemBind> = emptyList(),
  /**
   * Directories the container is *given a copy of* instead, and holds alone from its start.
   *
   * Only for content whose absence from this machine's view is the point - what an SSH host serves, which the other side
   * has to cross the connection to see (`SshHostedProject`). Everything else belongs in [extraBinds].
   */
  val filesToCopy: List<ContainerFile> = emptyList(),
  /**
   * The file the container records its screen into, `null` only for a headless one, which runs no X server to record.
   *
   * A path of this machine, because it is a path of both: the recording goes under the launch's log directory, which is on
   * a bind mount, so it is published with the rest of the logs without anything having to be copied out.
   */
  val screenRecordingFile: Path? = null,
)

class DockerIDEHandle(private val container: IdeContainer) : IDEHandle {
  override val id: String = container.container.containerId

  override val isAlive: Boolean
    get() = container.container.isRunning

  override fun kill() {
    container.container.stop()
  }
}

class IdeContainer(val config: ContainerConfig) {
  companion object {
    private val commonNetwork = Network.newNetwork()
    internal const val hostLoopbackAddress: String = "127.0.0.1"
    internal val displayNum = 0

    /** What `Xvfb` offers and `ffmpeg` grabs; passing it to both saves ffmpeg an `xdpyinfo` this image would have to carry. */
    private const val screenGeometry: String = "1920x1080"

    /**
     * The font of the timestamp `ffmpeg` draws over the recording, named outright rather than left to fontconfig: the
     * `drawtext` filter fails the whole recording when it resolves no font, and `fonts-dejavu-core` is installed below
     * for exactly this.
     */
    private const val timestampFontFile: String = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"

    /** Where the recorder in a container says why it recorded nothing, which is the only place that ever says so. */
    const val ffmpegLogName: String = "ffmpeg.log"

    /** The account the image creates and the IDE runs as; an SSH login into the container lands in it. */
    internal val userName: String = System.getProperty("user.name")

    /** `$HOME` inside a container, as the Dockerfile below sets it. */
    internal val userHome: String = "/home/$userName"

    /** The real `~/.ssh` of the account the IDE in a container runs as, so `jetbrainsd` finds the keys where it looks. */
    internal val sshDirectoryInContainer: String = "${userHome}/.ssh"

    // Published 1:1 to the host for headful containers; connect via localhost:<port>.
    internal const val x11vncRfbPort: Int = 5900   // x11vnc RFB — for a native VNC client
    internal const val novncWebPort: Int = 6080   // noVNC web UI — http://localhost:6080/vnc.html
  }

  // Caller-requested ports plus the VNC stack for headful runs (started by the xvfb script below).
  private val effectivePorts: List<Int> =
    config.portsToPopulate + if (config.isHeadless) emptyList() else listOf(x11vncRfbPort, novncWebPort)

  // The image user and the runtime user carry the host ids. A Podman machine keeps the host ids on its virtiofs mounts.
  // Docker Desktop remaps the mount ids to the container user, so the host ids work for both. Windows has no Unix ids,
  // so 1000 stands in.
  private val hostUid: Long = if (SystemInfo.isWindows) 1000L else UnixSystem().uid
  private val hostGid: Long = if (SystemInfo.isWindows) 1000L else UnixSystem().gid

  // sshd is in every image because one image (`ide-image-for-tests`) serves all dockerized tests, and a Dockerfile
  // differing per test kind would rebuild it whenever the kinds alternate. Starting sshd is per container.
  @Language("Dockerfile")
  private val dockerFileContent = """
    FROM debian
    ARG USER_UID
    ARG USER_GID
    ARG USER_NAME
    RUN  \
      apt-get update && apt-get install --no-install-recommends -y \
      default-jdk gcc git openssh-client openssh-server less curl \
      libxtst-dev libxext-dev libxrender-dev libfreetype6-dev \
      libfontconfig1 libgtk2.0-0 libxslt1.1 libxxf86vm1 xvfb procps net-tools \
      xorg x11-apps x11vnc novnc websockify ffmpeg fonts-dejavu-core fluxbox \
      && rm -rf /var/lib/apt/lists/* \
      && mkdir -p /run/sshd && ssh-keygen -A \
      && (groupadd -g ${'$'}USER_GID ${'$'}USER_NAME || true) \
      && useradd -ms /bin/bash -u ${'$'}USER_UID -g ${'$'}USER_GID ${'$'}USER_NAME

    ENV XAUTHORITY=/tmp/xauth/Xauthority

    USER ${'$'}USER_NAME
    ENV HOME=/home/${'$'}USER_NAME
    # at its first start fluxbox creates ~/.fluxbox and calls sync(), which takes many seconds on a busy machine;
    # without a display it only creates the config and exits
    RUN fluxbox >/dev/null 2>&1; test -f ${'$'}HOME/.fluxbox/init
    HEALTHCHECK --interval=1s CMD true
  """.trimIndent()

  // The packages of `ConfigurationStorage.addDockerImagePackages` are one more layer at the end. So an image with them
  // shares all the layers above with the common image, and only that layer builds.
  private val imagePackages: List<String> = ConfigurationStorage.dockerImagePackages()

  private val imageName: String =
    if (imagePackages.isEmpty()) "ide-image-for-tests"
    else "ide-image-for-tests-" + imagePackages.joinToString(" ").hashCode().toUInt().toString(16)

  private val packagesLayer: String = if (imagePackages.isEmpty()) "" else "\n" + """
    USER root
    RUN apt-get update && apt-get install --no-install-recommends -y ${imagePackages.joinToString(" ")} \
      && rm -rf /var/lib/apt/lists/*
    USER ${'$'}USER_NAME
  """.trimIndent()

  val container: GenericContainer<*> = buildContainer()

  private fun buildContainer(): GenericContainer<*> = GenericContainer(
    // named, and locally kept past this JVM unlike everything else testcontainers makes: the `apt-get` layer above is
    // over a minute of a from-scratch build, and the layers of an image dropped on exit are the build cache, so dropping
    // it is what makes the next run pay that minute again. A Dockerfile changed here still rebuilds - docker matches its
    // cache instruction by instruction - so what is kept can only ever be the image this very code asks for.
    //
    // On CI the image is dropped as usual, because there it buys nothing: agents are ephemeral, so nothing built in one
    // build is there for the next one anyway, and this way no agent that does outlive its builds accumulates the image.
    ImageFromDockerfile(imageName, /* deleteOnExit = */ CIServer.instance.isBuildRunningOnCI)
      .withFileFromString("Dockerfile", dockerFileContent + packagesLayer)
      .withBuildArg("USER_UID", hostUid.toString())
      .withBuildArg("USER_GID", hostGid.toString())
      .withBuildArg("USER_NAME", userName)
  )
    .logToStarter("DOCKER")
    .apply {
      if (config.commonNetwork) {
        withNetwork(commonNetwork)
      }
      if (config.networkAlias != null) {
        withNetworkAliases(config.networkAlias)
      }

      // no SELinux relabel of a bind source: the Testcontainers default asks the engine to relabel the whole tree
      addFileSystemBind(config.workingDir, config.workingDir, BindMode.READ_WRITE, SelinuxContext.NONE)
      config.extraBinds.forEach { addFileSystemBind(it.source, it.target, it.getMode(), SelinuxContext.NONE) }
      // copied once the container is created, i.e. before the IDE runs; empty for every run without an SSH host, which
      // is what keeps a plain dockerized run entirely bind-mounted
      config.filesToCopy.forEach { withCopyFileToContainer(MountableFile.forHostPath(it.local), it.pathInContainer) }
      ConfigurationStorage.additionDockerBinds().forEach { addFileSystemBind(it.source, it.target, it.getMode(), SelinuxContext.NONE) }

      val additionalPorts = ConfigurationStorage.additionDockerPorts().filter { it !in effectivePorts }
      portBindings = (effectivePorts + additionalPorts).map { port -> "$hostLoopbackAddress:$port:$port" }
      // Docker Desktop defines this name of the host itself, and Docker on Linux does not
      withExtraHost(DOCKER_TEST_MACHINE_HOST, "host-gateway")
      waitingFor(Wait.forHealthcheck())
      withEnv(config.env)

      val command = startupCommand()
      withCreateContainerCmdModifier { cmd ->
        cmd.withCmd(command)
        // The runtime user carries the host ids too, so the bind mounts stay writable when a cached image has other ids.
        if (!SystemInfo.isWindows) {
          cmd.withUser("$hostUid:$hostGid")
        }
      }
    }

  /**
   * The container's command: the VNC stack for headful runs, then the IDE.
   * IDE args go as positionals so `&` in a remote-dev join link isn't re-parsed by the shell.
   */
  private fun startupCommand(): List<String> {
    val xvfbScript = if (!config.isHeadless) {
      """
    export DISPLAY=:$displayNum
    Xvfb :$displayNum -screen 0 ${screenGeometry}x24 -ac +extension GLX -noreset &
    x11vnc -display :$displayNum -shared -forever -loop500 \
        -rfbport $x11vncRfbPort -rfbportv6 $x11vncRfbPort \
        -logfile "${config.workingDir}/out/vnc.log" &
    /usr/share/novnc/utils/novnc_proxy \
        --vnc 0.0.0.0:$x11vncRfbPort --listen 0.0.0.0:$novncWebPort &
    """.trimIndent()
    }
    else ""

    // a headless container has no X server, and so nothing in it to record, whatever file it was given
    val recordingFile = config.screenRecordingFile?.takeIf { !config.isHeadless }
    val ideScript = if (recordingFile == null) "exec \"${'$'}@\"" else recordedIdeScript(recordingFile)
    val script = "$xvfbScript\n$ideScript"
    return listOf("/bin/sh", "-c", script, "sh") + config.arguments
  }

  /**
   * Runs the IDE with `ffmpeg` recording the display it draws on, and closes that recording once the IDE is gone.
   *
   * The IDE is a child of this shell instead of an `exec` of it, and that is the whole point: a container lives exactly as
   * long as its PID 1, so an `exec`ed IDE would take the recorder down with it the moment it exits - and `ffmpeg` writes
   * matroska's index when it is interrupted and nothing at all when it is killed. The shell stays PID 1, interrupts the
   * recorder once the IDE has exited, waits for the file to be closed, and exits with the IDE's own code all the same.
   *
   * What to record is not decided here: the command is [FFMpegScreenRecorder.recordingArgs], the platform's own, argument
   * for argument, so that a recording made in a container is the same kind of file as one made anywhere else. What this
   * shell adds is what that class cannot do from outside - starting `ffmpeg` on a display only this container has, and
   * outliving the IDE long enough to close the file.
   */
  private fun recordedIdeScript(recordingFile: Path): String {
    val ffmpegLog = recordingFile.resolveSibling(ffmpegLogName)
    // the image has ffmpeg on the `PATH`, needs no `xdpyinfo` because Xvfb was given this very geometry above, and is
    // too slim for `drawtext` to resolve a font on its own
    val recorderCommand = FFMpegScreenRecorder.recordingArgs(display = ":$displayNum",
                                                             videoSize = screenGeometry,
                                                             outputFile = recordingFile.pathString,
                                                             executable = "ffmpeg",
                                                             fontFile = timestampFontFile).joinToString(" ") { it.asShellWord() }
    return """
    # Xvfb announces itself with nothing but its socket, and ffmpeg gives up at once on a display that isn't there yet -
    # waited for in a subshell that `exec`s into ffmpeg, so the IDE below starts no later than it does today and the pid
    # the wait is remembered by is ffmpeg's own
    (
      attempts=0
      while [ ! -e /tmp/.X11-unix/X$displayNum ] && [ ${'$'}attempts -lt 60 ]; do
        attempts=${'$'}((attempts + 1))
        sleep 0.5
      done
      exec $recorderCommand
    ) >${ffmpegLog.pathString.asShellWord()} 2>&1 &
    recorder=${'$'}!
    "${'$'}@" &
    ide=${'$'}!
    # the IDE being a child, a `docker stop` lands on this shell now: pass it on
    trap 'kill -TERM ${'$'}ide 2>/dev/null' TERM INT
    # a trap running is enough to end a `wait`, so it is reissued until what ended it is the IDE itself - which is also
    # what makes `status` the IDE's own code rather than the signal that came in while it was shutting down
    while :; do
      wait ${'$'}ide
      status=${'$'}?
      kill -0 ${'$'}ide 2>/dev/null || break
    done
    # deaf to that stop from here on, so closing the recording is never itself what gets interrupted
    trap '' TERM INT
    kill -INT ${'$'}recorder 2>/dev/null
    wait ${'$'}recorder
    exit ${'$'}status
    """.trimIndent()
  }

  /** [this] as a single `sh` word, which is what it takes for a command line built elsewhere to survive `sh -c` intact. */
  private fun String.asShellWord(): String = "'" + replace("'", "'\\''") + "'"
}

private fun SystemBind.getMode(): BindMode {
  when (this.mode) {
    com.intellij.ide.starter.models.BindMode.READ_ONLY -> return BindMode.READ_ONLY
    com.intellij.ide.starter.models.BindMode.READ_WRITE -> return BindMode.READ_WRITE
  }
}
