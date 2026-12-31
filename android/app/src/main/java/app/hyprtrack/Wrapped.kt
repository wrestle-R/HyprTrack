package app.hyprtrack

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val vinyl = Color(0xff171627)
private val melon = Color(0xffff9d66)
private val mint = Color(0xff78efcf)
private val butter = Color(0xffffe685)

@Composable fun WrappedLink(open: ()->Unit) {
    Surface(onClick=open,shape=RoundedCornerShape(22.dp),color=vinyl,modifier=Modifier.fillMaxWidth()) {
        Row(Modifier.padding(20.dp),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Title("HyprTrack Wrapped",22,mint)
                Gap(4); Note("Explore your year so far",color=Color.White)
            }
            Disc(65)
        }
    }
}
@Composable private fun Disc(side: Int) {
    Canvas(Modifier.size(side.dp)) {
        val r = size.minDimension/2
        drawCircle(melon,r)
        for(i in 0..7) drawCircle(vinyl, r*(.48f+i*.066f),style=Stroke(r*.027f))
        drawCircle(mint,.39f*r)
        drawCircle(vinyl,.11f*r)
    }
}

@Composable fun WrappedPage(s: State, close: () -> Unit) {
    val context=LocalContext.current
    val scope = rememberCoroutineScope()
    var year by rememberSaveable { mutableIntStateOf(s.today.year) }
    var part by rememberSaveable(year) { mutableIntStateOf(0) }
    var landscape by rememberSaveable { mutableStateOf(false) }
    val data by produceState<Report?>(null,year,s.days) {
        value = context.tracker.year(year)
    }
    Surface(color=vinyl) {
        Box(Modifier.safeDrawingPadding().fillMaxSize(),contentAlignment=Alignment.Center) {
            Column(Modifier.widthIn(max=700.dp).verticalScroll(rememberScrollState()).padding(22.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    TextButton(onClick={ if(year>1970) year-- }) { Text("Earlier",color=mint) }
                    Title("Wrapped $year",23,Color.White, Modifier.weight(1f))
                    if (year<s.today.year) TextButton(onClick={ year++ }) { Text("Later",color=mint) }
                    TextButton(onClick=close) {Text("Done",color=Color.White)}
                }
                Gap(16)
                val report = data
                if (report == null) CircularProgressIndicator(color=mint)
                else if (report.total==0L && report.focused==0L) {
                    Disc(120);Gap(24)
                    Title("Your story starts here.",34,butter)
                    Gap(); Text("No saved screen time or completed focus sessions for $year yet.",color=Color.White)
                } else {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                        repeat(4) { Box(Modifier.weight(1f).height(4.dp).background(if(it<=part) mint else Color(0xff4a4959))) }
                    }
                    Gap(25)
                    AnimatedContent(part,modifier=Modifier.fillMaxWidth().animateContentSize(), label="Year chapter") { step ->
                        Column {
                            when(step) {
                                0 -> {
                                    Disc(132)
                                    Gap(25)
                                    Title(duration(report.total),48,melon)
                                    Title("on screen",30,Color.White)
                                    Gap()
                                    Text("Across ${report.active} active days in $year. Your longest streak lasted ${report.streak} days.",color=Color.White)
                                    Gap(18)
                                    val best=report.days.maxByOrNull { it.total }
                                    if(best!=null && best.total>0) Note("Busiest day · ${best.date.shortName()} · ${duration(best.total)}",color=mint)
                                }
                                1 -> {
                                    Title("Your most used apps",33,butter)
                                    Gap(18)
                                    report.apps.take(5).forEachIndexed { i, (id,ms) ->
                                        Gap(8);Title("${i+1}   ${s.label(id)}",if (i==0) 30 else 21,Color.White)
                                        Gap(5);Note("${duration(ms)} · ${100*ms/report.total}% of screen time",color=mint)
                                        Gap(6);Meter(ms.toFloat()/report.apps.first().second,melon)
                                    }
                                    if(report.apps.isEmpty()) Text("No app activity for this year.",color=Color.White)
                                }
                                2 -> {
                                    if (report.total>0) {
                                        Title(hour(report.peak),46,mint)
                                        Title("was your peak hour",27,Color.White)
                                        Gap(18)
                                        Row(Modifier.fillMaxWidth().height(125.dp),horizontalArrangement=Arrangement.spacedBy(3.dp),verticalAlignment=Alignment.Bottom) {
                                            report.hours.forEachIndexed { i,ms ->
                                                Box(Modifier.weight(1f).height((4+120f*ms/report.hours.max().coerceAtLeast(1)).dp)
                                                    .background(if(i==report.peak) butter else melon, RoundedCornerShape(4.dp)))
                                            }
                                        }
                                    }
                                    Gap(20);Title(duration(report.focused),36,butter)
                                    Note("in completed focus sessions",color=Color.White)
                                    if(report.days.any { it.networks>0 }) {
                                        Gap(18);Title(formatBytes(report.bytes.total),36,melon)
                                        Note("reported by Android across ${report.days.count {it.networks>0}} days",color=Color.White)
                                    }
                                }
                                else -> {
                                    Title("Your snapshot",26,mint);Gap(14)
                                    val image = remember(s.labels,report,year,landscape) {
                                        snapshot(context,report,year,s.labels,landscape)
                                    }
                                    Image(image.asImageBitmap(),"Yearly usage snapshot",Modifier.fillMaxWidth().heightIn(max=490.dp))
                                    Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                                        TextButton(onClick={landscape=false}) {Text("Portrait",color=if(landscape) Color.White else mint)}
                                        TextButton(onClick={landscape=true}) {Text("Landscape",color=if(landscape) mint else Color.White)}
                                    }
                                    Note("This image includes your top app and totals. Check the preview before sharing.",color=Color.White)
                                    Button(onClick={scope.launch { share(context,image) }},colors=ButtonDefaults.buttonColors(containerColor=mint,contentColor=vinyl)) { Text("Share image") }
                                }
                            }
                        }
                    }
                    Gap(22)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                        if(part>0) TextButton(onClick={part--}) { Text("Back",color=Color.White) } else Spacer(Modifier.width(1.dp))
                        Button(onClick={part=(part+1)%4},colors=ButtonDefaults.buttonColors(containerColor=butter,contentColor=vinyl)) {
                            Text(when (part) { 2 -> "Snapshot";3 -> "Replay";else -> "Next" })
                        }
                    }
                }
            }
        }
    }
}

fun snapshot(context: Context, report: Report, year: Int, labels: Map<String,String>, wide: Boolean): Bitmap {
    val w = if(wide) 1600 else 1080
    val h = if(wide) 1000 else 1540
    val image=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
    val canvas=Canvas(image)
    val p=Paint(Paint.ANTI_ALIAS_FLAG)
    val display=context.resources.getFont(R.font.display)
    val body=context.resources.getFont(R.font.emphasis)
    val dark=0xff171627.toInt()
    val white=0xfff9f4eb.toInt()
    val green=0xff78efcf.toInt()
    val gold=0xffffe685.toInt()
    val orange=0xffff9d66.toInt()
    canvas.drawColor(dark)
    fun line(value:String,x:Float,y:Float,size:Float,max:Float,color:Int,label:Boolean=false) {
        p.color=color
        p.typeface=if(label) body else display
        p.textSize=size
        val text=value.take(44)
        if (p.measureText(text)>max) p.textSize*=max/p.measureText(text)
        canvas.drawText(text,x,y,p)
    }
    line("HyprTrack Wrapped",64f,104f,54f,w-365f,green)
    line(year.toString(),w-230f,104f,65f,175f,white)
    line(duration(report.total),60f,if(wide) 324f else 344f,if(wide) 204f else 178f,w-120f,orange)
    line("on screen  /  ${report.active} active days",68f,if(wide) 395f else 424f,46f,w-125f,white,true)
    val bottom=if(wide) 646f else 825f
    val step=(w-128f)/24
    report.hours.forEachIndexed { index,ms ->
        val bar=10f+(if(wide) 170f else 290f)*ms/report.hours.max().coerceAtLeast(1)
        p.color=if(index==report.peak && ms>0) gold else green
        canvas.drawRoundRect(64+index*step,bottom-bar,64+(index+1)*step-7,bottom,12f,12f,p)
    }
    val top=report.apps.firstOrNull()?.first
    val entries=listOf("Top app" to (labels[top] ?: top ?: "No data"),
        "Longest streak" to "${report.streak} days","Peak hour" to if(report.total>0) hour(report.peak) else "No data",
        "Focus" to duration(report.focused))
    entries.forEachIndexed { i,(key,value) ->
        val cols=if(wide) 4 else 2
        val cell=(w-128f)/cols
        val x=64f+(i%cols)*cell
        val y=(if(wide) 735f else 946f)+(i/cols)*252f
        line(key,x,y,35f,cell-18,green,true)
        line(value,x,y+93,65f,cell-18,white)
    }
    line("Based on saved activity on this device",64f,h-55f,30f,w-128f,orange,true)
    return image
}

private suspend fun share(context: Context, image: Bitmap) {
    try {
        val uri=withContext(Dispatchers.IO) {
            val folder=File(context.cacheDir,"wrapped").apply { mkdirs() }
            val file=File(folder,"HyprTrack-${java.util.UUID.randomUUID()}.png")
            file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
            FileProvider.getUriForFile(context,"app.hyprtrack.snapshot",file)
        }
        val intent=Intent(Intent.ACTION_SEND).apply {
            type="image/png"
            putExtra(Intent.EXTRA_STREAM,uri)
            clipData=ClipData.newUri(context.contentResolver,"Wrapped",uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.launchSafely(Intent.createChooser(intent,"Share Wrapped"))
    } catch (_: Exception) {
        Toast.makeText(context,"Couldn't create your snapshot.",Toast.LENGTH_LONG).show()
    }
}
