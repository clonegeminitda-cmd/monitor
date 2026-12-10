package com.opmonitor.performance.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Runs the real activation command in a POSIX sh with stub `pm`, `pgrep`, `pkill` and a fake Scene
 * data folder. The stubs track the daemon with a marker file, like Scene's up.sh starting scene-daemon.
 */
class SceneAdbTest {
    private fun run(installed: Boolean, running: Boolean, files: Boolean, scriptStarts: Boolean, restart: Boolean): Pair<SceneAdb.Result, String> {
        val root = Files.createTempDirectory("scene").toFile()
        val bin = File(root, "bin").apply { mkdirs() }
        val data = File(root, "data").apply { mkdirs() }
        val marker = File(root, "daemon.running")
        if (running) marker.writeText("1")
        fun stub(name: String, body: String) = File(bin, name).apply { writeText("#!/bin/sh\n$body\n"); setExecutable(true) }
        stub("pm", if (installed) "echo package:/data/app/base.apk" else "exit 1")
        stub("pgrep", "[ \"$1\" = scene-daemon ] && [ -f '${marker.path}' ] && echo 123")
        stub("pkill", "[ \"$1\" = scene-daemon ] && rm -f '${marker.path}'")
        stub("sleep", "exit 0")
        if (files) {
            File(data, "daemon").writeText("bin")
            File(data, "up.sh").writeText(if (scriptStarts) "echo 'Scene-Daemon OK! ^_^'; echo 1 > '${marker.path}'" else "echo 'Scene-Daemon Fail! @_@'")
        }
        val cmd = SceneAdb.command(restart).replace(SceneAdb.DIR, data.path)
        val p = ProcessBuilder("/bin/sh", "-c", cmd).redirectErrorStream(true)
        p.environment()["PATH"] = bin.path + ":/usr/bin:/bin"
        val proc = p.start()
        val out = proc.inputStream.bufferedReader().readText(); proc.waitFor()
        root.deleteRecursively()
        return SceneAdb.parse(out) to out
    }

    @Test fun notInstalled() = assertEquals(SceneAdb.Result.NOT_INSTALLED, run(false, false, true, true, false).first)
    @Test fun alreadyRunningIsLeftAlone() {
        val (r, out) = run(true, true, true, true, false)
        assertEquals(SceneAdb.Result.ALREADY_RUNNING, r); assertFalse(out.contains("Scene-Daemon"))
    }
    @Test fun missingScriptAsksToOpenScene() = assertEquals(SceneAdb.Result.NO_SCRIPT, run(true, false, false, true, false).first)
    @Test fun startsDaemon() {
        val (r, out) = run(true, false, true, true, false)
        assertEquals(SceneAdb.Result.OK, r); assertTrue(out.contains("Scene-Daemon OK"))
    }
    @Test fun scriptRanButNoDaemon() = assertEquals(SceneAdb.Result.FAILED, run(true, false, true, false, false).first)
    @Test fun restartKillsThenStarts() = assertEquals(SceneAdb.Result.OK, run(true, true, true, true, true).first)
    @Test fun commandNeverUsesPgrepF() = assertFalse(SceneAdb.command(false).contains("-f scene") || SceneAdb.command(true).contains("-f scene"))
    @Test fun garbageIsUnknown() = assertEquals(SceneAdb.Result.UNKNOWN, SceneAdb.parse("error: closed"))
}
