package android.view
import android.content.Context
import android.graphics.Canvas
class MotionEvent(val actionMasked:Int, val eventTime:Long, val history:List<Long> = listOf(),
    val eventTimeNanos: Long = eventTime * 1_000_000L,
    val pointerCount: Int = 1, val synthetic: Boolean = false,
    val resampledHistory: Set<Int> = emptySet()) {
    class PointerCoords { var isResampled=false }
    fun getPointerCoords(index:Int, coords:PointerCoords) {
        check(index==0)
        coords.isResampled=synthetic
    }
    fun getHistoricalPointerCoords(pointer:Int, index:Int, coords:PointerCoords) {
        check(pointer==0)
        coords.isResampled=index in resampledHistory
    }
    fun getHistoricalEventTimeNanos(index:Int) = history[index]*1_000_000L

    val x = 30f
    val y = 40f
    val historySize get() = history.size
    fun getHistoricalEventTime(index:Int) = history[index]
    companion object { const val ACTION_DOWN=0; const val ACTION_UP=1; const val ACTION_MOVE=2; const val ACTION_CANCEL=3; const val ACTION_POINTER_DOWN=5 }
}
class Metrics { val density=1f }
class Resources { val displayMetrics=Metrics() }
open class View(val context: Context) {
    val width=400; var height=480
    var contentDescription: CharSequence? = null
    val resources=Resources()
    open fun onDraw(canvas:Canvas) {}
    open fun onTouchEvent(event:MotionEvent):Boolean = false
    fun requestUnbufferedDispatch(e:MotionEvent){check(e.actionMasked==0)}
    var timer: Runnable?=null
    fun postDelayed(task:Runnable, delay:Long){check(delay>0);timer=task}
    fun removeCallbacks(task:Runnable){ if (timer===task) timer=null }
    open fun onDetachedFromWindow(){}
    fun invalidate(){}
}
