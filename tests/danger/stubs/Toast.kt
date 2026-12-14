package android.widget
import android.content.Context
class Toast {
    fun show() { shown++ }
    companion object {
        var shown = 0
        const val LENGTH_LONG = 1
        fun makeText(context:Context, res:Int, duration:Int) = Toast()
    }
}
