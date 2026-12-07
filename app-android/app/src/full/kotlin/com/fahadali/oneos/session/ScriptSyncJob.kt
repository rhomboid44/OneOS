package com.fahadali.oneos.session

import android.content.Context
import com.fahadali.oneos.core.root.RootScript
import com.fahadali.oneos.core.root.RootShell
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * In-app switcher script sync: fetches the latest plain `.sh` switcher scripts from
 * GitHub (`switcher/assets/`), checks POSIX shell syntax locally (`sh -n`), and
 * installs changed scripts into `/data/local/tmp/oneos/` via root's `sync-script` verb
 * while updating `files.sha256`—so script fixes take seconds without rebuilding the APK.
 *
 * Only plain `.sh` scripts in [RootScript.HOT_SCRIPTS] are synced; binaries, DEX, APKs,
 * and system images are never touched.
 */
object ScriptSyncJob : BackgroundJob<ScriptSyncJob.State>(State(), "oneos-script-sync") {
    enum class Phase { IDLE, SYNCING, DONE, FAILED }

    data class State(
        val phase: Phase = Phase.IDLE,
        val done: Int = 0,
        val total: Int = 0,
        val current: String? = null,
        val updated: Int = 0,
        val unchanged: Int = 0,
        val message: String? = null,
    ) {
        val busy: Boolean get() = phase == Phase.SYNCING
    }

    private const val PREFS = "oneos-script-sync"
    private const val KEY_REPO = "repo"
    private const val KEY_BRANCH = "branch"
    const val DEFAULT_REPO = "rhomboid44/OneOS"
    const val DEFAULT_BRANCH = "main"
    private const val MAX_SCRIPT_BYTES = 2 * 1024 * 1024
    private val REPO_RE = Regex("^[A-Za-z0-9_.-]{1,64}/[A-Za-z0-9_.-]{1,64}$")
    private val BRANCH_RE = Regex("^[A-Za-z0-9._/-]{1,64}$")

    fun repo(ctx: Context): String =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_REPO, DEFAULT_REPO)
            ?.takeIf { REPO_RE.matches(it) && ".." !in it }
            ?: DEFAULT_REPO

    fun branch(ctx: Context): String =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_BRANCH, DEFAULT_BRANCH)
            ?.takeIf { BRANCH_RE.matches(it) && ".." !in it && !it.startsWith("/") && !it.endsWith("/") }
            ?: DEFAULT_BRANCH

    fun sourceSpec(ctx: Context): String = "${repo(ctx)}@${branch(ctx)}"

    /**
     * Parses `"owner/repo"`, `"owner/repo@branch"`, or a pasted GitHub URL
     * (e.g. `https://github.com/owner/repo/tree/branch/...`); returns null if invalid.
     */
    fun parseSource(raw: String): Pair<String, String>? {
        var s = raw.trim()
        if (s.isEmpty()) return DEFAULT_REPO to DEFAULT_BRANCH
        s = s.removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .removePrefix("https://raw.githubusercontent.com/")
            .removePrefix("http://raw.githubusercontent.com/")
            .trim('/')
        // Handle pasted GitHub tree/blob/raw URLs: owner/repo/(tree|blob)/branch/... -> owner/repo@branch
        val parts = s.split('/')
        if (parts.size >= 2 && !parts[0].contains('@') && !parts[1].contains('@')) {
            val owner = parts[0].trim()
            val repo = parts[1].removeSuffix(".git").trim()
            val restStart = if (parts.size >= 3 && (parts[2] == "tree" || parts[2] == "blob")) 3 else 2
            if (parts.size == 2) {
                s = "$owner/$repo"
            } else {
                val branchPart = parts.drop(restStart).joinToString("/")
                    .replace(Regex("/switcher(/assets(/.*)?)?$"), "")
                    .trim('/')
                s = if (branchPart.isNotEmpty()) "$owner/$repo@$branchPart" else "$owner/$repo"
            }
        }
        val at = s.indexOf('@')
        val repoPart = (if (at >= 0) s.substring(0, at) else s).trim()
        val branchPart = (if (at >= 0) s.substring(at + 1) else DEFAULT_BRANCH)
            .replace(Regex("/switcher(/assets(/.*)?)?$"), "")
            .trim()
            .ifEmpty { DEFAULT_BRANCH }
        if (!REPO_RE.matches(repoPart) || ".." in repoPart) return null
        if (!BRANCH_RE.matches(branchPart) || ".." in branchPart || branchPart.startsWith("/") || branchPart.endsWith("/")) return null
        return repoPart to branchPart
    }

    fun setSource(ctx: Context, raw: String): Boolean {
        val parsed = parseSource(raw) ?: return false
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_REPO, parsed.first)
            .putString(KEY_BRANCH, parsed.second)
            .apply()
        return true
    }

    private fun othersBusy() =
        StageCheck.state.busy || PrepareJob.state.busy || LaunchJob.state.busy ||
            LogJob.state.busy || OldStagesJob.state.busy || RemoveJob.state.busy

    fun canStart(): Boolean = !state.busy && !othersBusy()

    fun start(ctx: Context) {
        if (!canStart()) return
        val app = ctx.applicationContext
        val names = RootScript.HOT_SCRIPTS.sorted()
        val repoName = repo(app)
        val branchName = branch(app)
        update(State(Phase.SYNCING, done = 0, total = names.size, current = names.firstOrNull()))
        executor.execute {
            var updated = 0
            var unchanged = 0
            val changedNames = mutableListOf<String>()
            val bust = System.currentTimeMillis()
            try {
                for ((idx, name) in names.withIndex()) {
                    update(State(Phase.SYNCING, done = idx, total = names.size, current = name, updated = updated, unchanged = unchanged))
                    val rawUrl = "https://raw.githubusercontent.com/$repoName/$branchName/switcher/assets/$name?t=$bust"
                    val bytes = try {
                        downloadScript(rawUrl, "$name ($repoName@$branchName)", "text/plain")
                    } catch (e: HttpStatusException) {
                        if (e.code != HttpURLConnection.HTTP_NOT_FOUND) throw e
                        // Fallback to GitHub Contents API when raw CDN edge caches a stale 404.
                        val apiUrl = "https://api.github.com/repos/$repoName/contents/switcher/assets/$name?ref=$branchName"
                        downloadScript(apiUrl, "$name ($repoName@$branchName)", "application/vnd.github.raw+json")
                    }
                    if (!startsWithShebang(bytes)) {
                        throw IOException("$name from $repoName@$branchName is not a shell script")
                    }
                    checkSyntax(app, name, bytes)
                    val sha = sha256Hex(bytes)
                    val reply = RootVerbs.run(
                        app,
                        RootScript.Verb.SYNC_SCRIPT,
                        listOf(name, bytes.size.toString(), sha),
                        feed = RootShell.Feed { it.write(bytes) },
                        silenceMs = 30_000L,
                        totalMs = 60_000L,
                    )
                    if (!reply.ok) {
                        throw IOException(reply.problem ?: "root refused $name")
                    }
                    if (reply.reply.results.any { it.startsWith("synced ") }) {
                        updated++
                        changedNames += name
                    } else {
                        unchanged++
                    }
                }
                val summary = when {
                    updated == 0 -> "All ${names.size} switcher scripts are already up to date ($repoName@$branchName)."
                    else -> "Updated $updated switcher script${if (updated == 1) "" else "s"} (${changedNames.joinToString(", ")}); $unchanged unchanged. Ready to switch."
                }
                update(State(Phase.DONE, done = names.size, total = names.size, updated = updated, unchanged = unchanged, message = summary))
                if (updated > 0) {
                    StageCheck.start(app, StageCheck.Mode.FULL)
                }
            } catch (e: Throwable) {
                val why = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                update(State(Phase.FAILED, done = state.done, total = names.size, updated = updated, unchanged = unchanged, message = "Script sync stopped: $why"))
            }
        }
    }

    private class HttpStatusException(val code: Int, message: String) : IOException(message)

    private fun downloadScript(urlStr: String, label: String, accept: String): ByteArray {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            useCaches = false
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "OneOS-ScriptSync")
        }
        try {
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw HttpStatusException(code, "$label: HTTP $code")
            }
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            conn.inputStream.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > MAX_SCRIPT_BYTES) {
                        throw IOException("$label exceeds 2 MiB limit")
                    }
                    out.write(buf, 0, n)
                }
            }
            if (out.size() == 0) throw IOException("$label is empty")
            return out.toByteArray()
        } finally {
            conn.disconnect()
        }
    }

    private fun startsWithShebang(bytes: ByteArray): Boolean =
        bytes.size >= 2 && bytes[0] == '#'.code.toByte() && bytes[1] == '!'.code.toByte()

    private fun checkSyntax(app: Context, name: String, bytes: ByteArray) {
        val tmp = File(app.cacheDir, "oneos_sync_$name")
        try {
            tmp.writeBytes(bytes)
            val proc = ProcessBuilder("/system/bin/sh", "-n", tmp.absolutePath)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().readText().trim()
            val code = proc.waitFor()
            if (code != 0) {
                throw IOException("$name failed shell syntax check: ${out.take(200)}")
            }
        } finally {
            tmp.delete()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) sb.append(String.format("%02x", b))
        return sb.toString()
    }
}
