package app.hyprtrack

import android.content.Context
import android.graphics.*
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.graphics.withSave
import kotlin.math.*

internal const val POSTER_SHORT_SIDE = 1080
internal const val POSTER_LONG_SIDE = 1600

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
    // shrinking all the other text on a page. Return the fitted advance so
    // adjacent text can follow this exact run, including any canvas scaling.
    private fun Canvas.write(value:String, x:Float, y:Float, size:Float, color:Int,
                             width:Float=322f, bold:Boolean=true, align:Paint.Align=Paint.Align.CENTER): Float {
        paint(color)
        pen.typeface = if (bold) display else body
        pen.textAlign = align
        pen.letterSpacing = if (bold) -.023f else -.006f
        pen.textSize = size
        val measured = pen.measureText(value)
        val baseline = -(pen.ascent()+pen.descent())*.5f
        if (measured <= width) {
            drawText(value,x,y+baseline,pen)
            return measured
        }
        // Re-measuring at a new font size rounds the advances again. Even a
        // two-pixel difference used to turn a six-digit total into "203,4…".
        // Scale the measured run about its alignment point instead. Only
        // unusually long labels should ever need an ellipsis.
        val scale = (width - 1f) / measured
        val floor = .58f
        val shorten = scale < floor && value.length > 12
        val factor = if (shorten) floor else scale
        val label = if (shorten) TextUtils.ellipsize(value,pen,(width-1f)/floor,
            TextUtils.TruncateAt.END).toString() else value
        withSave {
            translate(x,y)
            scale(factor,factor)
            drawText(label,0f,baseline,pen)
        }
        return factor * if (shorten) pen.measureText(label) else measured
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

    fun chapter(c:Canvas, w:Float, h:Float, chapter:Chapter, story:YearStory?, year:Int,
                status:String?, progress:Float, selection:Int? = null) = c.withSave {
        val stage = StoryStage(w,h)
        if (stage.scale <= 0f || story != null && chapter !in story.chapters) return@withSave
        translate(stage.left,stage.top)
        scale(stage.scale,stage.scale)
        val t = progress
        val fg = chapter.ink
        val appear = t.ramp(0f,.15f)
        val subtitle = t.ramp(.16f,.12f)
        val radius = min(145f,stage.artY*.89f)
        fun art(block: Canvas.() -> Unit) = withSave {
            translate(0f,stage.artY)
            block()
        }
        fun copy(block: Canvas.() -> Unit) = withSave {
            translate(if (stage.wide) 360f else 0f,stage.textY)
            block()
        }

        if (chapter == Chapter.COVER || story == null) {
            art {
                translate((1-appear)*265f,0f)
                rotate((1-appear)*112f,180f,0f)
                record(this,180f,0f,radius,t)
            }
            copy {
                reveal(t.ramp(.035f,.14f)) {
                    write("Wrapped ’${year.toString().takeLast(2)}",180f,-43f,61f,plum,329f)
                }
                reveal(if (status == null) subtitle else 1f) {
                    write(status ?: story?.intro.orEmpty(),180f,18f,20f,plum,325f,false)
                    if (status == null && story?.busiest != null)
                        write("${duration(story.busiest.total)} of ${story.dailyUsage}",180f,46f,18f,plum,316f,false)
                }
            }
            return@withSave
        }
        val r = story.report
        when (chapter) {
            Chapter.TIME -> {
                art { dial(radius,0f,t.ramp(0f,.255f)) }
                copy {
                    val value = (story.amount*t.ramp(.05f,.205f)).roundToLong()
                    write(prettyNumber(value),180f,-55f,91f,fg)
                    write(story.totalLabel,180f,8f,28f,fg)
                    reveal(subtitle) {
                        write("Across ${dayCount(story.active.size)} in $year.",180f,59f,19f,fg,316f,false)
                        write(story.timeDetail,180f,84f,18f,fg,316f,false)
                    }
                }
            }
            Chapter.DEVICES -> {
                val devices = checkNotNull(story.overlap)
                val both = devices.simultaneous
                art {
                    val phone = duration(devices.phone)
                    val desktop = duration(devices.desktop)
                    val move = (1-appear)*125f
                    withSave {
                        translate(15f-move,-90f)
                        rotate(-8f,74f,81f)
                        drawRoundRect(0f,0f,149f,177f,24f,24f,paint(aqua))
                        drawRoundRect(53f,12f,96f,18f,3f,3f,paint(plum))
                        write("Phone",74f,63f,19f,plum,125f,false)
                        write(phone,74f,103f,38f,plum,129f)
                    }
                    withSave {
                        translate(174f+move,-62f)
                        rotate(7f,83f,66f)
                        drawRoundRect(0f,0f,166f,122f,13f,13f,paint(lemon))
                        drawRoundRect(-9f,127f,175f,139f,6f,6f,paint(lemon))
                        write("Desktop",83f,38f,19f,plum,145f,false)
                        write(desktop,83f,78f,38f,plum,145f)
                    }
                    reveal(subtitle) {
                        translate(170f,47f)
                        scale(.40f,.40f)
                        drawPath(seal,paint(orange))
                        write("+",0f,-4f,119f,plum,122f)
                    }
                }
                copy {
                    reveal(t.ramp(.06f,.16f)) {
                        write("Both screens at once",180f,-81f,23f,fg)
                        write(both?.let(::duration) ?: "Unknown",180f,-17f,76f,aqua)
                    }
                    reveal(subtitle) {
                        if (both != null && devices.combined != null) {
                            write("${duration(devices.combined)} combined",180f,54f,26f,fg)
                            write(story.overlapDetail,180f,85f,18f,fg,321f,false)
                        } else {
                            write("Some intervals are missing.",180f,47f,21f,fg)
                            write("Only device totals are available.",180f,78f,18f,fg,321f,false)
                        }
                    }
                }
            }
            Chapter.AWARD -> {
                art { medal(0f,radius*1.62f,t.ramp(0f,.195f)) }
                copy {
                    reveal(t.ramp(.095f,.12f)) {
                        write("Your most used app",180f,-84f,22f,fg,315f,false)
                        write(story.top,180f,-26f,62f,lemon,319f)
                    }
                    reveal(t.ramp(.225f,.095f)) {
                        write("${duration(story.apps.first().second)} in the foreground.",180f,45f,20f,fg,318f,false)
                        write("That's ${story.share}% of your ${story.usage}.",180f,74f,18f,fg,318f,false)
                    }
                }
            }
            Chapter.APPS -> {
                val row = if (stage.wide) min(68f,stage.height*.186f) else min(76f,stage.height*.128f)
                val start = stage.height*.5f - (row*story.apps.size + if(stage.wide) 0f else 110f)/2
                reveal(appear) {
                    val center = if (stage.wide) stage.artY else start+46f
                    write(if (story.apps.size==5) "Your top five" else "Your top apps",180f,center-19,52f,fg)
                    write("By ${story.usage}",180f,center+27,19f,fg,315f,false)
                }
                translate(if (stage.wide) 360f else 0f,start + if (stage.wide) 0f else 115f)
                story.apps.forEachIndexed { i,(name,time) ->
                    val fill=t.ramp(.06f+i*.035f,.18f)
                    drawRect(15f,0f,15f+330f*fill*time/story.apps.first().second,row,paint(if(i==0) cream else 0xffffac80.toInt()))
                    drawLine(15f,0f,345f,0f,paint(fg,1.7f))
                    reveal(t.ramp(.04f+i*.035f,.09f),14f) {
                        left("0${i+1}",24f,row/2,16f,fg,26f,false)
                        left(name,57f,row/2,25f,fg,184f)
                        write(duration(time),334f,row/2,17f,fg,86f,false,Paint.Align.RIGHT)
                    }
                    translate(0f,row)
                }
                drawLine(15f,0f,345f,0f,paint(fg,1.7f))
            }
            Chapter.STREAK -> {
                val count=story.streak.size
                art {
                    val columns=ceil(sqrt(count.toDouble())).toInt()
                    val rows=(count+columns-1)/columns
                    val size = radius*1.84f/columns
                    val peak = story.streak.maxOf { it.total }
                    story.streak.forEachIndexed { i,day ->
                        val k=t.ramp(.03f+.22f*i/count,.095f)
                        val x=180+(i%columns-(min(columns,count-i/columns*columns)-1)/2f)*size
                        val y=(i/columns-(rows-1)/2f)*size
                        val side=size*.451f*k
                        val color=Color.rgb(43+(179*day.total/peak).toInt(),113+(142*day.total/peak).toInt(),76)
                        drawRoundRect(x-side,y-side,x+side,y+side,.2f*side,.2f*side,paint(color))
                        if (size >= 44f && k > .9f) {
                            val label = if (day.total < peak/5) cream else plum
                            val detail = size >= 82f
                            val date = if (detail) day.date.stamp() else day.date.dayOfMonth.toString()
                            write(date,x,if (detail) y-size*.116f else y,min(38f,size*.223f),label,size*.8f)
                            if (detail) write(duration(day.total),x,y+size*.135f,min(26f,size*.151f),label,size*.8f,false)
                        }
                    }
                }
                copy {
                    write("Longest streak",180f,-91f,22f,fg,310f,false)
                    write((count*t.ramp(.05f,.19f)).roundToInt().toString(),180f,-23f,100f,lime)
                    write(if (count==1) "active day" else "days in a row",180f,41f,28f,fg)
                    reveal(subtitle) { write(story.streakSpan,180f,84f,19f,fg,312f,false) }
                }
            }
            Chapter.MONTHS, Chapter.CLOCK -> {
                val monthly = chapter == Chapter.MONTHS
                val bins = if (monthly) story.months else story.hours
                val peak = if (monthly) story.peakMonth else story.peakHour
                val usage = if (monthly) story.dailyUsage else story.hourUsage
                val selected = selection ?: peak
                val interval = if (monthly) "month" else "hour"
                art {
                    bars(bins,selected,18f,75f,324f,170f,t,fg,if (monthly) 0xffae321a.toInt() else 0xff6138aa.toInt())
                    if (monthly) repeat(12) {
                        write(monthName(it).take(1),29f+it*27,94f,16f,fg,23f,it==selected)
                    } else listOf("12 AM","6 AM","Noon","6 PM").forEachIndexed { i,label ->
                        left(label,18f+i*81f,96f,16f,fg,74f,false)
                    }
                }
                copy {
                    reveal(appear) {
                        write(if(selected == peak) "Your busiest $interval" else "By $interval",180f,-87f,22f,fg,325f,false)
                        write(if(monthly) monthName(selected) else hour(selected),180f,-27f,74f,fg)
                    }
                    reveal(subtitle) {
                        val range = if (monthly) "in $year" else "until ${hour(selected+1)}"
                        val label = if (bins[selected] == 0L) "No recorded $usage" else "${duration(bins[selected])} $range"
                        write(label,180f,38f,25f,fg)
                        val hint = if (story.overlap == null) "Tap a bar to explore each $interval."
                            else "${usage.replaceFirstChar { it.uppercase() }} · Tap a bar."
                        write(hint,180f,83f,18f,fg,317f,false)
                    }
                }
            }
            Chapter.RHYTHM -> {
                val rhythm = checkNotNull(story.rhythm)
                val peak = rhythm.byDay.filterNotNull().max()
                art {
                    val gap = 10f
                    for (i in 0..6) {
                        val weekend = i >= 5
                        val tint = if (weekend) lemon else aqua
                        val x = 34f+i*42f+if (weekend) gap else 0f
                        val level = 163f*(rhythm.byDay[i] ?: 0L)/peak*t.ramp(.019f*i,.18f)
                        drawRoundRect(x,-97f,x+31f,66f,16f,16f,paint(0xff66354b.toInt()))
                        drawRoundRect(x,66f-level,x+31f,66f,16f,16f,paint(tint))
                        write("MTWTFSS"[i].toString(),x+15.5f,91f,20f,tint,26f)
                    }
                }
                copy {
                    reveal(appear) {
                        write("Your weekly rhythm",180f,-79f,36f,fg)
                        write("Average ${story.dailyUsage} per active day",180f,-36f,18f,fg,322f,false)
                    }
                    reveal(subtitle) {
                        write(duration(rhythm.weekday),94f,24f,42f,aqua,153f)
                        write(duration(rhythm.weekend),266f,24f,42f,lemon,153f)
                        write("Weekdays",94f,70f,20f,fg,153f,false)
                        write("Weekends",266f,70f,20f,fg,153f,false)
                    }
                }
            }
            Chapter.PICKUPS -> {
                val count = r.pickups ?: 0
                art {
                    translate(180f,0f)
                    rotate(-12f+sin(t*PI.toFloat()*5)*6f)
                    val tint = 0xff4042c9.toInt()
                    repeat(3) { i ->
                        val wave = t.ramp(i*.04f,.25f)
                        for (side in listOf(-1,1)) withSave {
                            scale(side.toFloat(),1f)
                            val d = 82+i*24f
                            drawArc(-d,-d,d,d,-26f,52f*wave,false,paint(tint,7f))
                        }
                    }
                    drawRoundRect(-55f,-102f,55f,102f,21f,21f,paint(plum))
                    drawRoundRect(-48f,-95f,48f,95f,15f,15f,paint(lemon))
                    drawRoundRect(-14f,-89f,14f,-82f,4f,4f,paint(plum))
                    record(this,0f,0f,37f*appear,t)
                }
                copy {
                    write(prettyNumber((count*t.ramp(.02f,.22f)).roundToLong()),180f,-60f,85f,fg)
                    write(if(count == 1) "phone pickup" else "phone pickups",180f,1f,32f,fg)
                    reveal(subtitle) {
                        write("Measured on ${dayCount(story.pickupDays.size)}.",180f,51f,20f,fg,318f,false)
                        if (count > 0) story.busiestPickup?.let {
                            write("Most on ${it.date.stamp()} · ${it.pickups}",180f,80f,19f,fg)
                        }
                    }
                }
            }
            Chapter.MIX -> {
                val colors = listOf(lime,aqua,orange,0xffc4aeff.toInt())
                art {
                    val d = radius*.79f
                    var start = -90f
                    story.mix.forEachIndexed { i,(_,ms) ->
                        val angle = 360f*ms/story.classified
                        val arc = t.ramp(.04f*i,.19f)*angle
                        if (arc > 0f) drawArc(180-d,-d,180+d,d,start,arc,false,
                            paint(colors[i],d*.33f).apply { strokeCap=Paint.Cap.BUTT })
                        pen.strokeCap = Paint.Cap.ROUND
                        start += angle
                    }
                    write(duration(story.classified),180f,0f,42f,fg,d*1.44f)
                }
                copy {
                    write("Time by activity",180f,-95f,36f,fg)
                    write("Apps you've classified",180f,-55f,18f,fg,305f,false)
                    story.mix.forEachIndexed { i,(category,ms) ->
                        val y = -14f+i*35f
                        reveal(t.ramp(.12f+i*.03f,.1f),12f) {
                            drawCircle(38f,y,7f,paint(colors[i]))
                            left(category,58f,y,20f,fg,167f,false)
                            write(duration(ms),325f,y,23f,colors[i],101f,true,Paint.Align.RIGHT)
                        }
                    }
                }
            }
            Chapter.FOCUS -> {
                art {
                    translate(180f,0f)
                    repeat(7) { i ->
                        val d=radius*(1f-.126f*i)
                        drawArc(-d,-d,d,d,-90f+i*39f,310f*t.ramp(.02f*i,.2f),false,
                            paint(if(i%2==0) fg else cream,radius*.084f))
                    }
                    drawCircle(0f,0f,radius*.108f,paint(orange))
                }
                copy {
                    write(duration(r.focused),180f,-58f,78f,fg)
                    write("in focus sessions",180f,1f,28f,fg)
                    reveal(subtitle) {
                        write("You finished sessions on ${dayCount(story.focusDays.size)}.",180f,55f,19f,fg,312f,false)
                        write("Best day · ${duration(story.focusDays.maxOf { it.focusMs })}",180f,83f,19f,fg,315f,false)
                    }
                }
            }
            Chapter.TRAFFIC -> {
                art {
                    clipRect(0f,-140f,360f,140f)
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
                copy {
                    write("Dataflow",180f,-96f,21f,fg,310f,false)
                    reveal(appear) { write(formatBytes(r.bytes.total),180f,-44f,68f,aqua) }
                    reveal(subtitle) {
                        for ((i,item) in listOf("Downloaded" to r.bytes.rx,"Uploaded" to r.bytes.tx).withIndex()) {
                            val x = 94f+i*172f
                            write(formatBytes(item.second),x,20f,28f,fg,158f)
                            write(item.first,x,48f,17f,aqua,155f,false)
                        }
                        write("Recorded on ${dayCount(story.networkDays)}, including background data.",180f,90f,17f,fg,320f,false)
                    }
                }
            }
            Chapter.TICKET -> ticket(story,stage,appear,t)
            else -> Unit
        }
    }

    private fun Canvas.bars(bins:List<Long>, selected:Int, x:Float, y:Float, w:Float, h:Float, t:Float, bar:Int, hot:Int) {
        val unit=w/bins.size
        val peak=bins.max().coerceAtLeast(1)
        bins.forEachIndexed { i,ms ->
            val size = max(3f,t.ramp(.025f+i*.008f,.14f)*h*ms/peak)
            drawRoundRect(x+i*unit,y-size,x+(i+.80f)*unit,y,unit*.22f,unit*.22f,paint(if (i==selected) hot else bar))
            if (i==selected) drawCircle(x+(i+.4f)*unit,y-size-9f,4f,paint(hot))
        }
    }

    private fun Canvas.ticket(story:YearStory, stage:StoryStage, appear:Float, t:Float) = withSave {
        val wide = stage.wide
        val row = if (wide) 31f else 36f
        val w = if (wide) 610f else 298f
        val h = if (wide) max(215f,44f+story.summary.size*row) else 241f+story.summary.size*row
        val s = min(1.07f,(stage.height-44f)/h)
        translate(stage.width/2,stage.height*(1.5f-appear))
        rotate(14f-appear*(if (wide) 15.5f else 17f))
        scale(s,s)
        translate(-w/2,-h/2)
        drawRoundRect(5f,8f,w+5f,h+8f,18f,18f,paint(0xff092e2b.toInt()))
        drawRoundRect(0f,0f,w,h,17f,17f,paint(cream))
        withSave {
            if (wide) translate(0f,(h-208f)/2)
            left("HyprTrack  /  ${story.year}",19f,28f,20f,plum,260f)
            left(story.headline.first,17f,76f,57f,plum,262f)
            left(story.headline.second,20f,113f,19f,plum,258f)
            left(story.span,20f,141f,17f,plum,255f,false)
        }
        if (wide) {
            for (y in listOf(0f,h)) drawCircle(298f,y,11f,paint(Chapter.TICKET.paper))
            repeat(((h-28f)/12f).toInt()) { drawLine(298f,16f+12*it,298f,21f+12*it,paint(plum,1.25f)) }
        } else {
            for (x in listOf(0f,w)) drawCircle(x,166f,11f,paint(Chapter.TICKET.paper))
            repeat(23) { drawLine(16f+12*it,166f,21f+12*it,166f,paint(plum,1.25f)) }
        }
        story.summary.forEachIndexed { i,(key,value) ->
            val y=if (wide) h/2+(i-(story.summary.size-1)/2f)*row else 194f+i*row
            left(key,if (wide) 318f else 19f,y,16f,plum,114f,false)
            write(value,w-19f,y,20f,plum,143f,true,Paint.Align.RIGHT)
        }
        val end = if (wide) h/2+91f else h-18f
        repeat(64) {
            val k=t.ramp(.10f+.002f*it,.12f)
            if(k>0) drawRect(21+4*it.toFloat(),end-34*k,22f+4*it+(it*13%7)*.35f,end,paint(plum))
        }
    }

    // The preview, saved PNG and shared PNG all use the same in-memory print.
    @JvmOverloads
    fun poster(story:YearStory, light:Boolean, landscape:Boolean = false, hideApps:Boolean = false):Bitmap {
        val image=Bitmap.createBitmap(if (landscape) POSTER_LONG_SIDE else POSTER_SHORT_SIDE,
            if (landscape) POSTER_SHORT_SIDE else POSTER_LONG_SIDE, Bitmap.Config.ARGB_8888)
        val panel=if (light) 0xffe7e4dd.toInt() else 0xff292635.toInt()
        val text=if (light) plum else cream
        val metrics=story.metrics
        val spotlight=story.spotlight(hideApps)
        Canvas(image).apply {
            drawColor(if (light) cream else plum)
            val top = if (landscape) 338f else 392f
            tile(24f,24f,if (landscape) 840f else 1032f,top,36f,orange) {
                val available = if (landscape) 476f else 560f
                left("HyprTrack Wrapped  ${story.year}",36f,top*.15f,46f,plum,available)
                left(story.headline.first,26f,top*.46f,top*.45f,plum,available+10)
                left(story.headline.second,38f,top*.75f,44f,plum,available)
                left("${story.source}  /  ${story.span}",40f,top*.89f,33f,plum,available,false)
                record(this,if (landscape) 734f else 884f,top*.52f,top*.63f)
            }
            val awardWidth = if (landscape) 694f else 1032f
            val awardHeight = if (landscape) top else 248f
            tile(if (landscape) 882f else 24f,if (landscape) 24f else 434f,awardWidth,awardHeight,36f,0xffc1adff.toInt()) {
                left(spotlight.name,39f,awardHeight*.192f,41f,plum,awardWidth-238)
                left(spotlight.value,34f,awardHeight*.492f,98f,plum,awardWidth-(if (landscape) 181f else 274f))
                left(spotlight.detail,40f,awardHeight*.83f,37f,plum,awardWidth-(if (landscape) 80 else 259),false)
                withSave {
                    translate(awardWidth-if (landscape) 84f else 122f,if (landscape) 77f else 124f)
                    if (landscape) scale(.6f,.6f)
                    rotate(10f)
                    drawPath(seal,paint(plum))
                    write("#1",0f,0f,72f,lemon,117f)
                }
            }
            val rowY = if (landscape) 380f else 700f
            val rowH = if (landscape) 264f else 242f
            val first = if (landscape) 374.5f else 534f
            val second = if (landscape) first else 480f
            val lower = if (landscape) rowY else 960f
            tile(24f,rowY,first,rowH,36f,0xff89e3bb.toInt()) {
                calendar(story,first,landscape)
            }
            fun metric(x:Float,y:Float,w:Float,color:Int,item:StoryMetric,bar:Boolean=false) {
                tile(x,y,w,rowH,36f,color) {
                    left(item.name,33f,rowH*.20f,38f,plum,w-66)
                    left(item.value,29f,rowH*.51f,94f,plum,w-(if(bar) 249 else 61))
                    left(item.detail,33f,rowH*.83f,33f,plum,w-65,false)
                    if (bar) bars(story.hours,story.peakHour,303f,156f,196f,100f,1f,plum,cream)
                }
            }
            metric(first+42f,rowY,second,lemon,metrics[0])
            metric(if (landscape) 24f+2*(first+18f) else 24f,lower,first,0xffffa3c8.toInt(),metrics[1],
                !landscape && story.peakAvailable && story.active.isNotEmpty())
            metric(if (landscape) 24f+3*(first+18f) else 576f,lower,second,0xff8cdcf7.toInt(),metrics[2])
            val bottomW = if (landscape) 1552f else 1032f
            tile(24f,if (landscape) 662f else 1220f,bottomW,if (landscape) 394f else 356f,36f,panel) {
                if (landscape) translate(0f,19f)
                timeline(story,bottomW,text,light)
            }
        }
        return image
    }

    private fun Canvas.calendar(story:YearStory,w:Float,landscape:Boolean) {
        val days = story.records
        // Leave room for the longer "recorded days" on a traffic-only print.
        val maxCount = when {
            !landscape -> 208f
            story.active.isEmpty() -> 132f
            else -> 146f
        }
        val advance = left(days.size.toString(),30f,75f,105f,plum,maxCount)
        val labelX = 30f + advance + if (landscape) 15f else 28f
        left(story.calendarLabel,labelX,79f,42f,plum,w-labelX-24f)
        if (days.isEmpty()) return
        val stamps=days.associate { it.date to it.total }
        val peak=stamps.values.max().coerceAtLeast(1)
        val count=(days.last().date.toEpochDay()-days.first().date.toEpochDay()).toInt()+1
        val rows=when { count>49 -> 7; count>16 -> 3; else -> 1 }
        val cols=(count+rows-1)/rows
        val step=minOf(64f,(w-62f)/cols,97f/rows)
        repeat(count) { i ->
            val x=w/2-cols*step/2+i/rows*step
            val y=170f-rows*step/2+i%rows*step
            val value=stamps[days.first().date.plusDays(i.toLong())] ?: 0L
            val color=if(value==0L) 0xff70cfa8.toInt() else Color.rgb(11,136-(88.0*value/peak).toInt(),68)
            drawRoundRect(x,y,x+step*.82f,y+step*.82f,step*.2f,step*.2f,paint(color))
        }
    }

    private fun Canvas.timeline(story:YearStory,width:Float,text:Int,light:Boolean) {
        val days = story.records
        if (days.isEmpty()) return
        val first=days.first().date
        val last=days.last().date
        val monthly=first.month!=last.month
        val totals=days.groupBy { if(monthly) it.date.monthValue else it.date.dayOfMonth }
            .mapValues { (_,entries) -> entries.sumOf { it.total } }
        val range=if(monthly) first.monthValue..last.monthValue else first.dayOfMonth..last.dayOfMonth
        val title=if(monthly) "Monthly" else "Daily"
        left("$title ${story.chartLabel}",36f,54f,42f,text,530f)
        write(story.chartNote,width-37f,54f,33f,text,width-620f,false,Paint.Align.RIGHT)
        val step=(width-70)/range.count()
        val peak=totals.values.max().coerceAtLeast(1)
        range.forEachIndexed { i,d ->
            val v=totals[d] ?: 0
            val x=35f+(i+.5f)*step
            val w=min(127f,step*.79f)
            val bar=if(v==peak) orange else if(light) 0xff6040c6.toInt() else 0xffc1adff.toInt()
            val barHeight=max(5f,(if(range.count()<=7) 139f else 167f)*v/peak)
            drawRoundRect(x-w/2,273f-barHeight,x+w/2,273f,10f,10f,paint(bar))
            if (range.count()<=7 && v>0) {
                write(story.formatChartValue(v),x,246f-barHeight,29f,text,step-6f,false)
            }
            if (monthly || range.count()<=14 || i%3==0) {
                val label=if(monthly) monthName(d-1).take(3) else d.toString()
                write(label,x,311f,30f,text,max(51f,step-3),false)
            }
        }
    }
}
