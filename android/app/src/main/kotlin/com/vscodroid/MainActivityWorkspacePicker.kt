package com.vscodroid

import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.vscodroid.util.AppNotices
import com.vscodroid.util.Environment
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The folder chooser behind the floating Open button.
 *
 * The workbench's own File > Open Folder is in a menu bar a phone does not draw,
 * and what it opens is a path field, so on a device the only way to reach another
 * folder was the command palette — which needs the keyboard up and a command name
 * known by heart. This is the same choice as a list, opened by a control that is
 * on screen whenever the keyboard is down.
 *
 * Three routes, because the folders a person wants are in three different places:
 *  - a folder picked from the device before, which is a copy this app holds and
 *    syncs ([com.vscodroid.storage.SafStorageManager.getPersistedFolders]);
 *  - a folder inside the app's own tree, which is where the default projects
 *    directory, the terminal's home and every copied device folder live, reached
 *    by [showFolderBrowser] without the system picker;
 *  - a folder the system picker has never been shown, which is the SAF route and
 *    copies the folder in before opening it.
 *
 * A path typed by hand is the fourth, and exists because the copy of a device
 * folder is a real directory: its path can be pasted from the terminal, and
 * neither of the other routes leads there directly.
 *
 * The recents are read off the main thread: naming one asks the system for the
 * grants this app persists, which is a binder round trip per call.
 */
internal fun MainActivity.showWorkspacePicker() {
    if (isFinishing || isDestroyed) return
    // A folder switch is a navigation, and a navigation needs a server to answer
    // it. Offering the list before that only produces a load that is refused.
    // The way back to an editor somebody else runs is still offered: "Use the
    // built-in server" is one tap away in the other mode's menu, and without
    // this line going back the other way had no route at all — the address box
    // it needs is only reachable from the menu that mode draws.
    val port = serverPort
    if (port == 0) {
        AlertDialog.Builder(this)
            .setTitle(R.string.workspace_picker_title)
            .setMessage(R.string.workspace_picker_not_ready)
            .setPositiveButton(R.string.workspace_picker_external) { _, _ -> connectToExternalEditor() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        return
    }
    lifecycleScope.launch {
        val recents = withContext(Dispatchers.IO) {
            // The same cap the workbench's own Open Recent applies; a second, longer
            // list on a phone would be the whole dialog and none of the other routes.
            runCatching { safManager.getPersistedFolders().take(4) }.getOrDefault(emptyList())
        }
        if (isFinishing || isDestroyed) return@launch

        val actions = mutableListOf<Pair<String, () -> Unit>>()
        recents.forEach { folder ->
            actions += getString(R.string.workspace_picker_recent, folder.displayName) to
                { openRecentSafFolder(folder.uri) }
        }
        val home = Environment.getHomeDir(this@showWorkspacePicker)
        actions += getString(R.string.workspace_picker_browse) to { showFolderBrowser(File(home), port) }
        actions += getString(R.string.workspace_picker_device) to { openFolderPicker() }
        actions += getString(R.string.workspace_picker_path) to { askForFolderPath(port) }
        actions += getString(R.string.workspace_picker_external) to { connectToExternalEditor() }

        AlertDialog.Builder(this@showWorkspacePicker)
            .setTitle(R.string.workspace_picker_title)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}

/**
 * Lists the folders inside [directory], opens one on a tap and the directory
 * itself on the positive button.
 *
 * One dialog per step rather than a persistent list view: a stale dialog holding
 * a directory that has since been deleted, or a file that has become a directory,
 * is a row that does nothing when tapped. Rebuilding the list from the disk on
 * every step means what is shown is what is there.
 *
 * The listing is the app's own access, so a device folder that was never copied in
 * does not appear here — that route is the system picker, and the two are separate
 * entries in the chooser above for exactly this reason.
 */
internal fun MainActivity.showFolderBrowser(directory: File, port: Int) {
    if (isFinishing || isDestroyed) return
    val children = try {
        directory.listFiles { file -> file.isDirectory }?.sortedBy { it.name.lowercase() }
    } catch (e: SecurityException) {
        null
    }
    if (children == null) {
        AppNotices.showNotice(
            this,
            getString(R.string.workspace_picker_unreadable, directory.path),
            Toast.LENGTH_LONG,
        )
        return
    }
    if (children.isEmpty()) {
        AppNotices.showNotice(this, getString(R.string.workspace_picker_empty), Toast.LENGTH_SHORT)
        // Still worth showing: the positive button opens this directory, which is
        // the reason a person walked into an empty one.
    }
    val parent = directory.parentFile
    val rows = buildList {
        if (parent != null) add(getString(R.string.workspace_picker_parent) to parent)
        children.forEach { add(it.name to it) }
    }
    AlertDialog.Builder(this)
        .setTitle(directory.path)
        .setItems(rows.map { it.first }.toTypedArray()) { _, which ->
            showFolderBrowser(rows[which].second, port)
        }
        .setPositiveButton(R.string.workspace_picker_open_here) { _, _ ->
            navigateToFolder(port, directory.path)
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
}

/** A path typed rather than walked to: the copy of a device folder has one worth pasting. */
private fun MainActivity.askForFolderPath(port: Int) {
    val seed = openWorkspaceFolder ?: Environment.getHomeDir(this)
    val field = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        setText(seed)
        setSelection(seed.length)
        setSingleLine()
        hint = getString(R.string.workspace_picker_path_hint)
    }
    AlertDialog.Builder(this)
        .setTitle(R.string.workspace_picker_path)
        .setView(field)
        .setPositiveButton(android.R.string.ok) { _, _ ->
            val path = field.text.toString().trim()
            val target = File(path)
            if (!target.isDirectory) {
                AppNotices.showNotice(
                    this,
                    getString(R.string.workspace_picker_not_dir, path),
                    Toast.LENGTH_LONG,
                )
                return@setPositiveButton
            }
            navigateToFolder(port, target.path)
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
}
