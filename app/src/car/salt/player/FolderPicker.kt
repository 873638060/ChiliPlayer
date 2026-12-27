package car.salt.player

import android.app.AlertDialog
import android.net.Uri
import android.os.Environment
import android.view.KeyEvent
import android.widget.ArrayAdapter
import android.widget.ListView
import java.io.File
import java.io.IOException
import java.util.ArrayList
import java.util.Arrays

internal class FolderPicker {
    private val home: Home
    private val list: ListView
    private val dialog: AlertDialog
    private var current: File? = null
    private var generation: Int = 0
    private var closed: Boolean = false

    constructor(home: Home) {
        this.home = home
        list = ListView(home)
        dialog = AlertDialog.Builder(home).setTitle("选择音乐文件夹").setView(list).setNegativeButton("取消", null).setPositiveButton("选择此文件夹", null).create()
        dialog.setOnDismissListener({ d ->
            closed = true
            generation++
        })
        dialog.setOnKeyListener(action2@ { d, key, event ->
            if (key == KeyEvent.KEYCODE_BACK && current != null) {
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    parent()
                }
                return@action2 true
            }
            return@action2 false
        })
        dialog.setOnShowListener({ d ->
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener({ v ->
                if (current != null) {
                    val chosen: File = current!!
                    dialog.dismiss()
                    home.scan(Uri.fromFile(chosen))
                }
            })
            show(null)
        })
    }

    private fun parent() {
        val parent: File? = current!!.getParentFile()
        show((if (parent == null || current!!.equals(Environment.getExternalStorageDirectory()) || "/storage".equals(parent.getPath())) null else parent))
    }

    private fun show(folder: File?) {
        current = folder
        val token: Int = ++generation
        dialog.setTitle((if (folder == null) "选择存储位置" else folder.getAbsolutePath()))
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false)
        list.setAdapter(ArrayAdapter<String>(home, android.R.layout.simple_list_item_1, arrayOf("读取中…")))
        list.setOnItemClickListener(null)
        home.io.execute({
            val dirs = ArrayList<File>()
            var error: String = ""
            try {
                if (folder == null) {
                    dirs.add(Environment.getExternalStorageDirectory())
                    val storage: Array<File>? = File("/storage").listFiles()
                    if (storage != null) {
                        for (f in storage) {
                            if (f.isDirectory() && f.canRead() && !f.getName().equals("emulated") && !f.getName().equals("self")) {
                                var duplicate: Boolean = false
                                for (old in dirs) {
                                    if (old.getCanonicalFile().equals(f.getCanonicalFile())) {
                                        duplicate = true
                                    }
                                }
                                if (!duplicate) {
                                    dirs.add(f)
                                }
                            }
                        }
                    }
                } else {
                    val files: Array<File>? = folder.listFiles()
                    if (files == null) {
                        throw IOException()
                    }
                    Arrays.sort(files, { a, b -> a.getName().compareTo(b.getName(), ignoreCase = true) })
                    for (f in files) {
                        if (f.isDirectory() && !f.isHidden()) {
                            dirs.add(f)
                        }
                    }
                }
            } catch (e: Exception) {
                error = "目录不可读，请返回选择其他文件夹"
            }
            val problem: String = error
            home.ui(action7@ {
                if (closed || token != generation) {
                    return@action7
                }
                val names = ArrayList<String>()
                if (folder != null) {
                    names.add("↑ 上一级")
                }
                for (f in dirs) {
                    names.add((if (folder == null) f.getAbsolutePath() else f.getName()))
                }
                if (problem.isNotEmpty()) {
                    names.add(problem)
                } else if (folder != null && dirs.isEmpty()) {
                    names.add("没有子文件夹，可选择当前文件夹")
                }
                list.setAdapter(ArrayAdapter<String>(home, android.R.layout.simple_list_item_1, names))
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(folder != null && problem.isEmpty())
                list.setOnItemClickListener(action8@ { p, v, index, id ->
                    if (folder != null && index == 0) {
                        parent()
                        return@action8
                    }
                    val n: Int = index - ((if (folder == null) 0 else 1))
                    if (n >= 0 && n < dirs.size) {
                        show(dirs.get(n))
                    }
                })
                list.requestFocus()
                list.setSelection(0)
            })
        })
    }

    companion object {

        @JvmStatic
        fun open(home: Home) {
            FolderPicker(home).dialog.show()
        }
    }
}
