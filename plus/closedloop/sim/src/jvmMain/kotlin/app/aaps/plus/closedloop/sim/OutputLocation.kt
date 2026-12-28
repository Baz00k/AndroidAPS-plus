package app.aaps.plus.closedloop.sim

import java.io.File

/** What the command-line tools write is as personal as its source, so it may not land where the next `git add` would pick it up. */
internal fun outsideGitCheckout(option: String, path: String): File {
    val target = File(path).canonicalFile
    val repository = generateSequence(target) { it.parentFile }.firstOrNull { File(it, ".git").exists() }
    require(repository == null) { "--$option is inside the git checkout $repository; choose a place outside it" }
    return target
}
