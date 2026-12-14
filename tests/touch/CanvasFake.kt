@file:Suppress("UNUSED_PARAMETER")
package android.graphics
class Paint(flags:Int=0){
    companion object { const val ANTI_ALIAS_FLAG=1 }
    enum class Align { CENTER }
    enum class Style { FILL, STROKE }
    var style=Style.FILL; var alpha=255
    var color=0; var textSize=1f; var strokeWidth=1f
    var isFakeBoldText=false; var textAlign=Align.CENTER
    fun measureText(s:String):Float = 5f*s.length
}
class Canvas {
    val labels=mutableListOf<String>()
    val circles = mutableListOf<Float>()
    fun drawCircle(x:Float,y:Float,r:Float,p:Paint){circles += r}
    fun drawLine(a:Float,b:Float,c:Float,d:Float,p:Paint){}
    fun drawText(text:String,x:Float,y:Float,paint:Paint){labels+=text}
}
