package app.hyprtrack

import android.content.Context
import android.graphics.*
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.graphics.withSave
import kotlin.math.*
import java.util.Locale

// Coordinates match the desktop artwork. Use the same paths for the entry,
// cover and exported poster so there is no second, lower resolution asset.
internal class StoryArt(context: Context) {
    private val display = context.resources.getFont(R.font.display)
    private val body = context.resources.getFont(R.font.emphasis)
    private val pen = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val burst = stamp(19,110f,151f)
    private val seal = stamp(14,79f,99f)
    private val glint = Path().apply {
        moveTo(0f,-73f); quadTo(3f,-5f,72f,0f); quadTo(3f,4f,0f,76f)
        quadTo(-5f,4f,-72f,0f); quadTo(-4f,-5f,0f,-73f); close()
    }
    private val smile = Path().apply {
        moveTo(-63f,18f); cubicTo(-51f,90f,43f,91f,63f,18f)
        moveTo(-76f,25f); lineTo(-52f,13f); moveTo(52f,14f); lineTo(75f,26f)
    }
    private val waves = Path()
    private val foil = LinearGradient(-94f,-120f,94f,120f,
        intArrayOf(0xfff1b95b.toInt(),0xfffff2c3.toInt(),0xffff9281.toInt(),0xffd8b0ff.toInt(),lemon),null,Shader.TileMode.CLAMP)

    private fun stamp(teeth:Int, inner:Float, outer:Float) = Path().apply {
        repeat(teeth*2) {
            val r = if (it%2==0) outer else inner
            val x = cos(Math.PI*it/teeth).toFloat()*r
            val y = sin(Math.PI*it/teeth).toFloat()*r
            if (it==0) moveTo(x,y) else lineTo(x,y)
        }
        close()
    }
    private fun paint(color:Int, width:Float=0f): Paint = pen.apply {
        shader = null
        this.color = color
        strokeWidth = width
        style = if (width>0) Paint.Style.STROKE else Paint.Style.FILL
    }
    fun record(c:Canvas, x:Float, y:Float, r:Float, turn:Float=0f) = c.withSave {
        translate(x,y); scale(r/250,r/250); rotate(-13f)
        drawCircle(0f,0f,250f,paint(plum))
        repeat(10) { i ->
            drawCircle(0f,0f,155f+9*i,paint(if (i%3==0) 0xff746278.toInt() else 0xff423743.toInt(),2f))
        }
        withSave { rotate(turn*126f); drawPath(burst,paint(lemon)) }
        drawRoundRect(-45f,-56f,-24f,4f,11f,11f,paint(plum))
        val wink = if (turn==0f) 1f else (abs(turn-.52f)*17f).coerceIn(.13f,1f)
        drawRoundRect(22f,-26f-30*wink,43f,-26f+30*wink,11f,11f,paint(plum))
        drawPath(smile,paint(plum,10f))
        val scale = .93f+.09f*sin(turn*18f)
        withSave { translate(-200f,-161f); scale(scale,scale); drawPath(glint,paint(cream)) }
        withSave { translate(-237f,100f); scale(.57f,.57f); drawPath(glint,paint(cream)) }
    }

    // Baselines are optically centered. Bound unusual app labels without
    // shrinking all the other text on a page.
    private fun Canvas.write(value:String, x:Float, y:Float, size:Float, color:Int,
                             width:Float=322f, bold:Boolean=true, align:Paint.Align=Paint.Align.CENTER) {
        paint(color)
        pen.typeface = if (bold) display else body
        pen.textAlign = align
        pen.letterSpacing = if (bold) -.023f else -.006f
        pen.textSize = size
        val measured = pen.measureText(value)
        if (measured>width) pen.textSize = max(size*.58f,size*width/measured)
        val label = if (pen.measureText(value)>width+1f)
            TextUtils.ellipsize(value,pen,width,TextUtils.TruncateAt.END).toString() else value
        drawText(label,x,y-(pen.ascent()+pen.descent())*.5f,pen)
    }
    private fun Canvas.left(value:String,x:Float,y:Float,size:Float,color:Int,width:Float,bold:Boolean=true) =
        write(value,x,y,size,color,width,bold,Paint.Align.LEFT)
    private fun Canvas.tile(x:Float,y:Float,w:Float,h:Float,r:Float,color:Int,block:Canvas.()->Unit) = withSave {
        translate(x,y)
        clipPath(Path().apply { addRoundRect(0f,0f,w,h,r,r,Path.Direction.CW) })
        drawColor(color)
        block()
    }

    private fun Float.ramp(start:Float, length:Float):Float {
        val t = ((this-start)/length).coerceIn(0f,1f)
        return 1f-(1f-t).pow(3)
    }
    private inline fun Canvas.reveal(progress:Float, distance:Float=22f, draw:Canvas.()->Unit) {
        if (progress<=0) return
        withSave {
            translate(0f,(1f-progress)*distance)
            if(progress<1f) saveLayerAlpha(null,(255*progress).toInt())
            draw()
            if(progress<1f) restore()
        }
    }
    private fun Canvas.dial(r:Float, y:Float, phase:Float) = withSave {
        translate(180f,y); scale(r/200,r/200)
        repeat(60) { i ->
            val mark=i%5==0
            drawLine(0f,if(mark) -135f else -168f,0f,-187f,paint(plum,if(mark) 9f else 3f))
            rotate(6f)
        }
        withSave { rotate(phase*315f); drawLine(0f,0f,0f,-108f,paint(0xfff9441c.toInt(),18f)) }
        withSave { rotate(phase*390f); drawLine(0f,0f,0f,-139f,paint(0xfff9441c.toInt(),16f)) }
        drawCircle(0f,0f,17f,paint(plum))
    }
    private fun Canvas.medal(y:Float, size:Float, p:Float) = withSave {
        translate(180f,y)
        rotate(-9f+18f*(1-p))
        scale(size/210*(abs(cos(p*Math.PI)).toFloat()*.95f+.05f),size/210)
        for (i in 2 downTo 1) {
            val d=i*7f
            drawRoundRect(-94+d,-118+d,94+d,118+d,23f,23f,paint(if(i==2) 0xff493366.toInt() else 0xff9960d1.toInt()))
        }
        drawRoundRect(-94f,-118f,94f,118f,23f,23f,paint(cream).apply { shader=foil })
        if(p>.5f) write("01",0f,0f,137f,plum,169f)
        for (side in listOf(-1,1)) withSave {
            translate(side*65f,side*88f); scale(.22f,.22f); drawPath(glint,paint(plum))
        }
    }

    // Scale the artwork as one portrait composition and use the available
    // height between the controls. A wide window keeps the portrait stage.
    fun chapter(c:Canvas, w:Float, h:Float, chapter:Chapter, story:YearStory?, year:Int,
                status:String?, progress:Float) = c.withSave {
        val scale = min(w/360f,h/444f)
        if (scale<=0f) return@withSave
        val height = min(680f,h/scale)
        translate((w-scale*360)/2,(h-height*scale)/2)
        scale(scale,scale)
        val t = progress
        val fg = chapter.ink
        val appear = t.ramp(0f,.15f)
        val subtitle = t.ramp(.16f,.12f)
        if(chapter == Chapter.COVER || story == null) {
            val radius = min(147f,height*.254f)
            withSave {
                translate((1-appear)*265f,0f)
                rotate((1-appear)*112f,180f,height*.31f)
                record(this,180f,height*.31f,radius,t)
            }
            reveal(t.ramp(.035f,.14f)) {
                write("Wrapped ’${year.toString().takeLast(2)}",180f,height*.69f,61f,plum,329f)
            }
            reveal(if(status==null) subtitle else 1f) {
                write(status ?: story?.intro.orEmpty(),180f,height*.803f,19f,plum,321f,false)
                if (status==null && story?.busiest!=null)
                    write("${duration(story.busiest.total)} on screen",180f,height*.803f+25f,17f,plum,316f,false)
            }
            return@withSave
        }
        val r = story.report
        when(chapter) {
            Chapter.TIME -> {
                dial(min(126f,height*.23f),height*.27f,t.ramp(0f,.255f))
                val value = (story.amount*t.ramp(.05f,.205f)).roundToLong()
                write(String.format(Locale.US,"%,d",value),180f,height*.59f,min(96f,height*.18f),fg)
                write("${story.unit} on screen",180f,height*.59f+66f,29f,fg)
                reveal(subtitle) {
                    write("Across ${dayCount(story.active.size)} in $year.",180f,height*.85f,18f,fg,316f,false)
                    write(story.timeDetail,180f,height*.85f+24f,18f,fg,316f,false)
                }
            }
            Chapter.AWARD -> {
                medal(height*.30f,min(213f,height*.39f),t.ramp(0f,.195f))
                reveal(t.ramp(.095f,.12f)) {
                    write("Your most used app",180f,height*.61f,20f,fg,315f,false)
                    write(story.top,180f,height*.61f+55,62f,lemon,319f)
                }
                reveal(t.ramp(.225f,.095f)) {
                    write("${duration(story.apps.first().second)} in the foreground.",180f,height*.865f,19f,fg,318f,false)
                    write("That’s ${story.share}% of your screen time.",180f,height*.865f+25,18f,fg,318f,false)
                }
            }
            Chapter.APPS -> {
                val row = min(76f,height*.128f)
                val start = height*.5f - (row*story.apps.size+110f)/2
                reveal(appear) {
                    write(if(story.apps.size==5) "Your top five" else "Your top apps",180f,start+27,52f,fg)
                    write("By time on screen",180f,start+73,18f,fg,315f,false)
                }
                translate(0f,start+115)
                story.apps.forEachIndexed { i,(name,time) ->
                    val fill=t.ramp(.06f+i*.035f,.18f)
                    drawRect(15f,0f,15f+330f*fill*time/story.apps.first().second,row,paint(if(i==0) cream else 0xffffac80.toInt()))
                    drawLine(15f,0f,345f,0f,paint(fg,1.7f))
                    reveal(t.ramp(.04f+i*.035f,.09f),14f) {
                        left("0${i+1}",24f,row/2,16f,fg,26f,false)
                        left(name,57f,row/2,25f,fg,190f)
                        write(duration(time),334f,row/2,16f,fg,80f,false,Paint.Align.RIGHT)
                    }
                    translate(0f,row)
                }
                drawLine(15f,0f,345f,0f,paint(fg,1.7f))
            }
            Chapter.STREAK -> {
                val count=story.streak.size
                val columns=ceil(sqrt(count.toDouble())).toInt()
                val rows=(count+columns-1)/columns
                val size = min(256f,height*.395f)/columns
                val peak = story.streak.maxOf { it.total }
                story.streak.forEachIndexed { i,day ->
                    val k=t.ramp(.03f+.22f*i/count,.095f)
                    val x=180+(i%columns-(min(columns,count-i/columns*columns)-1)/2f)*size
                    val y=height*.272f+(i/columns-(rows-1)/2f)*size
                    val side=size*.451f*k
                    val color=Color.rgb(43+(179*day.total/peak).toInt(),113+(142*day.total/peak).toInt(),76)
                    drawRoundRect(x-side,y-side,x+side,y+side,.2f*side,.2f*side,paint(color))
                    if (size >= 44f && k > .9f) {
                        val label = if (day.total < peak/4) cream else plum
                        val detail = size >= 82f
                        val date = if (detail) day.date.stamp() else day.date.dayOfMonth.toString()
                        write(date,x,if (detail) y-size*.116f else y,min(38f,size*.223f),label,size*.8f)
                        if (detail) write(duration(day.total),x,y+size*.135f,min(26f,size*.151f),label,size*.8f,false)
                    }
                }
                write("Longest streak",180f,height*.56f,21f,fg,310f,false)
                write(((count*t.ramp(.05f,.19f)).roundToInt()).toString(),180f,height*.70f,112f,lime)
                write(if(count==1) "active day" else "days in a row",180f,height*.70f+60f,28f,fg)
                reveal(subtitle) { write(story.streakSpan,180f,height*.93f,18f,fg,312f,false) }
            }
            Chapter.CLOCK -> {
                reveal(appear) {
                    write("Your busiest hour",180f,height*.118f,22f,fg,325f,false)
                    write(hour(r.peak),180f,height*.26f,88f,fg)
                }
                hours(r,18f,height*.675f,324f,height*.258f,t,fg,cream)
                val labels = listOf("12 AM","6 AM","Noon","6 PM")
                labels.forEachIndexed { i,label -> left(label,18f+i*81f,height*.675f+21,14f,fg,74f,false) }
                reveal(subtitle) {
                    write("${duration(r.hours[r.peak])} between ${hour(r.peak)} and ${hour(r.peak+1)}",180f,height*.85f,20f,fg)
                    write("across ${dayCount(story.active.size)} of activity.",180f,height*.85f+25,18f,fg,312f,false)
                }
            }
            Chapter.FOCUS -> {
                val radius=min(height*.225f,134f)
                withSave {
                    translate(180f,height*.295f)
                    repeat(7) { i ->
                        val d=radius*(1f-.126f*i)
                        drawArc(-d,-d,d,d,-90f+i*39f,310f*t.ramp(.02f*i,.2f),false,
                            paint(if(i%2==0) fg else cream,radius*.084f))
                    }
                    drawCircle(0f,0f,radius*.108f,paint(orange))
                }
                write(duration(r.focused),180f,height*.65f,80f,fg)
                write("in focus sessions",180f,height*.65f+52f,28f,fg)
                reveal(subtitle) {
                    write("You finished sessions on ${dayCount(story.focusDays.size)}.",180f,height*.871f,18f,fg,312f,false)
                    write("Best day · ${duration(story.focusDays.maxOf { it.focusMs })}",180f,height*.871f+26,18f,fg,315f,false)
                }
            }
            Chapter.TRAFFIC -> {
                write("Dataflow",180f,height*.084f,23f,fg,310f,false)
                reveal(appear) { write(formatBytes(r.bytes.total),180f,height*.218f,75f,aqua) }
                withSave {
                    translate(0f,height*.48f)
                    for (i in 0..24) {
                        val f=i-12f
                        val phase=sin(2f*PI.toFloat()*t+i*.1f)*28f
                        waves.rewind()
                        waves.moveTo(-28f,4*f-28f)
                        waves.cubicTo(86f,-160+12*f+phase,178f,221f-7*f-phase,386f,5*f-34f)
                        withSave {
                            clipRect(-30f,-200f,-30+420*t.ramp(.006f*i,.22f),200f)
                            drawPath(waves,paint(if(i%5==0) lime else aqua,1.65f))
                        }
                    }
                }
                reveal(subtitle) {
                    for ((i,item) in listOf("Downloaded" to r.bytes.rx,"Uploaded" to r.bytes.tx).withIndex()) {
                        val x = 94f+i*172f
                        write(formatBytes(item.second),x,height*.754f,29f,fg,158f)
                        write(item.first,x,height*.754f+27,16f,aqua,155f,false)
                    }
                    write("Includes background traffic on ${dayCount(story.networkDays)}.",180f,height*.932f,16f,fg,320f,false)
                }
            }
            Chapter.TICKET -> ticket(story,height,appear,t)
            else -> Unit
        }
    }

    private fun Canvas.hours(r:Report,x:Float,y:Float,w:Float,h:Float,t:Float,bar:Int,hot:Int) {
        val unit=w/24
        val max=r.hours[r.peak].coerceAtLeast(1)
        r.hours.forEachIndexed { i,ms ->
            val size = max(3f,t.ramp(.025f+i*.008f,.14f)*h*ms/max)
            drawRoundRect(x+i*unit,y-size,x+(i+.80f)*unit,y,unit*.22f,unit*.22f,paint(if(i==r.peak) hot else bar))
        }
    }
    private fun Canvas.ticket(story:YearStory,height:Float,appear:Float,t:Float) = withSave {
        translate(180f,height*.5f+height*(1-appear))
        rotate(14f-appear*17f)
        val h=230f+story.summary.size*36f
        val s=min(1.08f,(height-42)/h)
        scale(s,s)
        translate(-149f,-h/2)
        drawRoundRect(5f,8f,303f,h+8f,18f,18f,paint(0xff092e2b.toInt()))
        drawRoundRect(0f,0f,298f,h,17f,17f,paint(cream))
        left("HyprTrack  /  ${story.year}",19f,30f,20f,plum,260f)
        val timed=story.active.isNotEmpty()
        left(duration(if(timed) story.report.total else story.report.focused),17f,82f,58f,plum,262f)
        left(story.span,20f,124f,18f,plum,255f,false)
        for (x in listOf(0f,298f)) drawCircle(x,151f,11f,paint(Chapter.TICKET.paper))
        repeat(23) { drawLine(16f+12*it,151f,21f+12*it,151f,paint(plum,1.25f)) }
        story.summary.forEachIndexed { i,(key,value) ->
            val y=180f+i*36f
            left(key,19f,y,16f,plum,114f,false)
            write(value,279f,y,20f,plum,143f,true,Paint.Align.RIGHT)
        }
        repeat(64) {
            val k=t.ramp(.10f+.002f*it,.12f)
            if(k>0) drawRect(21+4*it.toFloat(),h-18-34*k,22f+4*it+(it*13%7)*.35f,h-18f,paint(plum))
        }
    }

    // One portrait print. The preview and Android share sheet use this exact bitmap.
    fun poster(story:YearStory, light:Boolean):Bitmap {
        val image=Bitmap.createBitmap(1080,1600,Bitmap.Config.ARGB_8888)
        val r=story.report
        val tracked=story.active.isNotEmpty()
        val panel=if(light) 0xffe7e4dd.toInt() else 0xff292635.toInt()
        val text=if(light) plum else cream
        Canvas(image).apply {
            drawColor(if(light) cream else plum)
            tile(24f,24f,1032f,392f,36f,orange) {
                left("HyprTrack Wrapped  ${story.year}",36f,62f,46f,plum,557f)
                left(if(tracked) String.format(Locale.US,"%,d",story.amount) else duration(r.focused),
                    26f,183f,177f,plum,568f)
                left(if(tracked) "${story.unit} on screen" else "in focus sessions",38f,297f,44f,plum,574f)
                left(story.span,40f,349f,33f,plum,555f,false)
                record(this,884f,205f,247f)
            }
            tile(24f,434f,1032f,248f,36f,0xffc1adff.toInt()) {
                left(if(tracked) "Most used app" else "Best focus day",39f,48f,41f,plum,805f)
                val best = story.focusDays.maxByOrNull { it.focusMs }
                left(if(tracked) story.top else best!!.date.shortName(),34f,122f,98f,plum,758f)
                left(if(tracked) "${duration(story.apps.first().second)}   ·   ${story.share}% of screen time"
                    else duration(best!!.focusMs),40f,205f,37f,plum,773f,false)
                withSave {
                    translate(910f,124f); rotate(10f)
                    drawPath(seal,paint(plum)); write("#1",0f,0f,72f,lemon,117f)
                }
            }
            val days=if(tracked) story.active else story.focusDays
            tile(24f,700f,534f,242f,36f,0xff89e3bb.toInt()) {
                left(days.size.toString(),30f,75f,105f,plum,207f)
                val kind = if(tracked) "active" else "focus"
                left(if(days.size==1) "$kind day" else "$kind days",248f,79f,42f,plum,253f)
                val stamps=days.associate { it.date to if(tracked) it.total else it.focusMs }
                val max=stamps.values.max().coerceAtLeast(1)
                val count=(days.last().date.toEpochDay()-days.first().date.toEpochDay()).toInt()+1
                val rows=when { count>49 -> 7; count>16 -> 3; else -> 1 }
                val cols=(count+rows-1)/rows
                val step=minOf(64f,462f/cols,97f/rows)
                repeat(count) { i ->
                    val x=267f-cols*step/2+i/rows*step
                    val y=170f-rows*step/2+i%rows*step
                    val value=stamps[days.first().date.plusDays(i.toLong())] ?: 0L
                    val color=if(value==0L) 0xff70cfa8.toInt() else Color.rgb(11,136-(88*value/max).toInt(),68)
                    drawRoundRect(x,y,x+step*.82f,y+step*.82f,step*.2f,step*.2f,paint(color))
                }
            }
            fun metric(x:Float,y:Float,w:Float,color:Int,name:String,value:String,detail:String,bar:Boolean=false) {
                tile(x,y,w,242f,36f,color) {
                    left(name,33f,49f,38f,plum,w-66)
                    left(value,29f,126f,94f,plum,w-(if(bar) 249 else 61))
                    left(detail,33f,201f,33f,plum,w-65,false)
                    if(bar) hours(r,303f,156f,196f,100f,1f,plum,cream)
                }
            }
            if (tracked) {
                metric(576f,700f,480f,lemon,"Longest streak",dayCount(story.streak.size),story.streakSpan)
                metric(24f,960f,534f,0xffffa3c8.toInt(),"Peak hour",hour(r.peak),"${duration(r.hours[r.peak])} across active days",true)
            } else {
                metric(576f,700f,480f,lemon,"Daily focus",duration(r.focused/days.size),"Average on focus days")
                metric(24f,960f,534f,0xffffa3c8.toInt(),"First session",days.first().date.shortName(),"First saved focus day")
            }
            if(r.bytes.total>0) metric(576f,960f,480f,0xff8cdcf7.toInt(),"Dataflow",formatBytes(r.bytes.total),
                "↓ ${formatBytes(r.bytes.rx)}    ↑ ${formatBytes(r.bytes.tx)}")
            else metric(576f,960f,480f,0xff8cdcf7.toInt(),"Focus",duration(r.focused),"Completed sessions")
            tile(24f,1220f,1032f,356f,36f,panel) {
                val first=days.first().date
                val last=days.last().date
                val monthly=first.month!=last.month
                val totals=days.groupBy { if(monthly) it.date.monthValue else it.date.dayOfMonth }
                    .mapValues { (_,entries) -> entries.sumOf { if(tracked) it.total else it.focusMs } }
                val range=if(monthly) first.monthValue..last.monthValue else first.dayOfMonth..last.dayOfMonth
                val title=if(monthly) "Monthly" else "Daily"
                left(title + if(tracked) " screen time" else " focus time",36f,54f,42f,text,540f)
                if(tracked && r.focused>0) write("${duration(r.focused)} in focus",995f,54f,33f,text,396f,false,Paint.Align.RIGHT)
                val step=962f/range.count()
                val max=totals.values.max().coerceAtLeast(1)
                range.forEachIndexed { i,d ->
                    val v=totals[d] ?: 0
                    val x=35f+(i+.5f)*step
                    val w=min(127f,step*.79f)
                    val bar=if(v==max) orange else if(light) 0xff6040c6.toInt() else 0xffc1adff.toInt()
                    val barHeight=max(5f,(if(range.count()<=7) 139f else 167f)*v/max)
                    drawRoundRect(x-w/2,273f-barHeight,x+w/2,273f,10f,10f,paint(bar))
                    if (range.count()<=7 && v>0) {
                        write(duration(v),x,246f-barHeight,29f,text,step-6f,false)
                    }
                    if (monthly || range.count()<=14 || i%3==0) {
                        val label=if(monthly) java.time.Month.of(d).getDisplayName(java.time.format.TextStyle.SHORT,Locale.US) else d.toString()
                        write(label,x,311f,30f,text,max(51f,step-3),false)
                    }
                }
            }
        }
        return image
    }
}
