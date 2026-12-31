package app.hyprtrack

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.provider.MediaStore
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import java.io.File

@Composable fun WrappedLink(open: ()->Unit) {
    val context = LocalContext.current
    val art = remember(context) { StoryArt(context) }
    Surface(onClick=open,shape=RoundedCornerShape(22.dp),color=Color(orange),modifier=Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start=20.dp,end=8.dp),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical=16.dp)) {
                Title("HyprTrack Wrapped",23,Color(plum))
                Gap(4)
                Note("Explore your year so far",color=Color(plum))
            }
            Canvas(Modifier.size(96.dp,110.dp)) {
                art.record(drawContext.canvas.nativeCanvas,size.width*.62f,size.height*.53f,size.width*.53f)
            }
        }
    }
}

@Composable fun WrappedPage(s: State, close: () -> Unit) {
    val activity = LocalActivity.current as MainActivity
    var year by rememberSaveable { mutableIntStateOf(s.today.year) }
    var attempt by remember { mutableIntStateOf(0) }
    var years by remember { mutableStateOf(emptyList<Int>()) }
    key(year,attempt) {
        var story by remember { mutableStateOf<YearStory?>(null) }
        var failed by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            try {
                years = (listOf(s.today.year) + activity.tracker.years()).distinct()
                val report = activity.tracker.year(year)
                story = YearStory(report,year,s.labels)
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { failed = true }
        }
        StoryPlayer(story,year,years,failed,{ year=it },{ attempt++ },close)
    }
}

@Composable private fun StoryPlayer(story: YearStory?, year:Int, years:List<Int>, failed:Boolean,
                                    choose:(Int)->Unit, retry:()->Unit, close:()->Unit) {
    val activity = LocalActivity.current as MainActivity
    val art = remember(activity) { StoryArt(activity) }
    val chapters = story?.chapters ?: listOf(Chapter.COVER)
    val reduced = !ValueAnimator.areAnimatorsEnabled()
    val reader = activity.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled
    var paused by rememberSaveable { mutableStateOf(reduced || reader) }
    var selected by rememberSaveable { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    val index = selected.coerceIn(chapters.indices)
    val chapter = chapters[index]
    val fg = Color(chapter.ink)
    val last = chapter==Chapter.POSTER
    val playable = chapters.size>1 && !last
    val clock = remember(story,index) { Animatable(0f) }
    val showComplete = remember(story,index) { paused || reduced }
    val loading = remember { Animatable(0f) }
    LaunchedEffect(story,failed,reduced) {
        if (story==null && !failed && !reduced) {
            // Fast local reads transition directly into the cover's entrance.
            delay(120)
            loading.animateTo(1f,infiniteRepeatable(tween(2200,easing=LinearEasing)))
        }
    }
    val status = when {
        failed -> "Couldn’t read your saved year."
        story==null -> "Adding up your year…"
        else -> null
    }
    fun go(position:Int) { selected=position.coerceIn(chapters.indices) }
    BackHandler(index>0) { go(index-1) }
    DisposableEffect(activity,chapter.ink) {
        val bars = WindowCompat.getInsetsController(activity.window,activity.window.decorView)
        val previousStatus = bars.isAppearanceLightStatusBars
        val previousNav = bars.isAppearanceLightNavigationBars
        bars.isAppearanceLightStatusBars = chapter.ink==plum
        bars.isAppearanceLightNavigationBars = chapter.ink==plum
        onDispose {
            bars.isAppearanceLightStatusBars = previousStatus
            bars.isAppearanceLightNavigationBars = previousNav
        }
    }
    LaunchedEffect(clock,paused,menu,reduced) {
        if(paused || menu || reduced || !playable) return@LaunchedEffect
        activity.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val length = if(chapter==Chapter.TICKET || chapter==Chapter.APPS) 8500 else 6500
            clock.animateTo(1f,tween(((1-clock.value)*length).toInt(),easing=LinearEasing))
            if (selected==index) go(index+1)
        }
    }
    val paper by animateColorAsState(Color(chapter.paper),tween(if(reduced) 0 else 240),label="Story paper")
    Box(Modifier.fillMaxSize().background(paper).safeDrawingPadding(),contentAlignment=Alignment.Center) {
        Column(Modifier.widthIn(max=540.dp).fillMaxSize()) {
            if (chapters.size>1) Canvas(Modifier.fillMaxWidth().padding(start=16.dp,end=16.dp,top=9.dp).height(4.dp)) {
                val gap=4.dp.toPx()
                val step=(size.width+gap)/chapters.size
                for (i in chapters.indices) {
                    val fill=when { i<index || (i==index && last) -> 1f; i>index -> 0f; else -> clock.value.coerceAtLeast(.04f) }
                    val start=Offset(i*step,0f)
                    drawRoundRect(fg.copy(alpha=.22f),start,Size(step-gap,size.height),CornerRadius(size.height))
                    if(fill>0) drawRoundRect(fg,start,Size((step-gap)*fill,size.height),CornerRadius(size.height))
                }
            }
            Row(Modifier.fillMaxWidth().padding(start=18.dp,end=8.dp),verticalAlignment=Alignment.CenterVertically) {
                Glyph(TODAY,fg)
                Spacer(Modifier.width(5.dp))
                Text("HyprTrack",Modifier.weight(1f),color=fg,fontFamily=Display,fontWeight=FontWeight.Bold,
                    fontSize=19.sp,letterSpacing=(-.5).sp,maxLines=1)
                Box {
                    if(years.size>1) TextButton(onClick={menu=true}) { Text("$year ▾",color=fg) }
                    else Text(year.toString(),color=fg,fontFamily=Outfit,fontSize=15.sp)
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                        years.forEach { choice ->
                            DropdownMenuItem(text={Text("$choice")},onClick={menu=false;choose(choice)})
                        }
                    }
                }
                if (playable) IconButton(onClick={go(chapters.lastIndex)}) {
                    Icon(Icons.Default.Share,"Preview snapshot",tint=fg,modifier=Modifier.size(20.dp))
                }
                IconButton(onClick=close) { Icon(Icons.Default.Close,"Close Wrapped",tint=fg) }
            }
            if(last && story!=null) {
                PosterPage(story,{go(index-1)},{paused=reduced || reader;go(0)})
            } else {
                val description = remember(chapter,story,status) { status ?: story?.describe(chapter).orEmpty() }
                val gestures = if(!playable) Modifier else Modifier
                    .pointerInput(index,story) {
                        var dx=0f
                        detectHorizontalDragGestures(onDragStart={ dx=0f },onDragEnd={
                            if(dx < -42.dp.toPx()) go(index+1)
                            if(dx > 42.dp.toPx()) go(index-1)
                        }) { change,delta -> change.consume(); dx+=delta }
                    }.pointerInput(index,story) {
                        detectTapGestures { offset ->
                            when {
                                offset.x<size.width*.28f -> go(index-1)
                                offset.x>size.width*.72f -> go(index+1)
                                !reduced -> paused=!paused
                            }
                        }
                    }
                Box(Modifier.weight(1f).fillMaxWidth().then(gestures).semantics {
                    contentDescription=description
                    liveRegion=LiveRegionMode.Polite
                }) {
                    AnimatedContent(chapter,modifier=Modifier.fillMaxSize(),label="Chapter",transitionSpec={
                        val direction=if(targetState.ordinal>initialState.ordinal) 1 else -1
                        if(reduced) EnterTransition.None togetherWith ExitTransition.None
                        else (slideInHorizontally(tween(280)) { it*direction/3 } + fadeIn(tween(220))) togetherWith
                             (slideOutHorizontally(tween(210)) { -it*direction/3 } + fadeOut(tween(150)))
                    }) { scene ->
                        Canvas(Modifier.fillMaxSize()) {
                            val frame = when {
                                story==null && !failed && !reduced -> {
                                    if (loading.value==0f) return@Canvas
                                    .22f+.78f*loading.value
                                }
                                !playable || scene!=chapter || showComplete || reduced -> 1f
                                else -> clock.value
                            }
                            art.chapter(drawContext.canvas.nativeCanvas,size.width,size.height,scene,story,year,status,frame)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),
                    horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                    if(playable) {
                        IconButton(onClick={go(index-1)},enabled=index>0,modifier=Modifier.background(fg.copy(alpha=.1f),CircleShape)) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack,"Previous story",tint=if(index>0) fg else fg.copy(alpha=.33f))
                        }
                        if(!reduced) TextButton(onClick={paused=!paused}) {
                            Text(if(paused) "Play" else "Pause",color=fg,fontSize=16.sp)
                        } else Text("${index+1} / ${chapters.size}",color=fg)
                        Button(onClick={go(index+1)},colors=ButtonDefaults.buttonColors(containerColor=fg,contentColor=paper),
                            contentPadding=PaddingValues(horizontal=17.dp),modifier=Modifier.heightIn(min=48.dp)) {
                            Text(if(index==chapters.lastIndex-1) "Snapshot" else "Next",fontSize=16.sp)
                            Spacer(Modifier.width(6.dp))
                            Icon(Icons.AutoMirrored.Filled.ArrowForward,null,Modifier.size(19.dp))
                        }
                    } else {
                        if(failed) TextButton(onClick=retry) { Text("Try again",color=fg) }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick=close) { Text("Close",color=fg) }
                    }
                }
            }
        }
    }
}

@Composable private fun ColumnScope.PosterPage(story:YearStory,back:()->Unit,replay:()->Unit) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var light by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val image = key(story,light) {
        produceState<Bitmap?>(null) {
            value=withContext(Dispatchers.Default) { StoryArt(ctx).poster(story,light) }
        }.value
    }
    val fg=Color(cream)
    fun output(save:Boolean) {
        if(image==null || busy) return
        busy=true
        scope.launch {
            try {
                if(save) {
                    saveImage(ctx,image,story.year)
                    Toast.makeText(ctx,"Saved to Pictures / HyprTrack",Toast.LENGTH_SHORT).show()
                } else share(ctx,image)
            } catch (e:CancellationException) { throw e }
              catch (_: Exception) { Toast.makeText(ctx,"Couldn’t export your snapshot.",Toast.LENGTH_LONG).show() }
            finally { busy=false }
        }
    }
    Box(Modifier.fillMaxWidth().weight(1f).padding(horizontal=12.dp),contentAlignment=Alignment.Center) {
        if(image==null) CircularProgressIndicator(color=fg)
        else Image(image.asImageBitmap(),story.describe(Chapter.POSTER),Modifier.fillMaxSize())
    }
    Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.SpaceBetween) {
        IconButton(onClick=back) { Icon(Icons.AutoMirrored.Filled.ArrowBack,"Previous story",tint=fg) }
        TextButton(onClick=replay) { Text("Replay",color=fg) }
        TextButton(onClick={light=!light}) { Text(if(light) "Use dark" else "Use light",color=fg) }
    }
    Row(Modifier.fillMaxWidth().padding(start=16.dp,end=16.dp,bottom=8.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Button(onClick={output(true)},enabled=image!=null && !busy,modifier=Modifier.weight(1f).heightIn(min=48.dp),
            colors=ButtonDefaults.buttonColors(containerColor=Color(cream),contentColor=Color(plum))) { Text("Save PNG") }
        Button(onClick={output(false)},enabled=image!=null && !busy,modifier=Modifier.weight(1f).heightIn(min=48.dp),
            colors=ButtonDefaults.buttonColors(containerColor=Color(orange),contentColor=Color(plum))) { Text("Share") }
    }
}

internal suspend fun saveImage(context: Context, image:Bitmap, year:Int) = withContext(Dispatchers.IO) {
    val resolver=context.contentResolver
    val values=ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME,"HyprTrack Wrapped $year.png")
        put(MediaStore.Images.Media.MIME_TYPE,"image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/HyprTrack")
        put(MediaStore.Images.Media.IS_PENDING,1)
    }
    val uri=checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values))
    try {
        checkNotNull(resolver.openOutputStream(uri)).use { check(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING,0)
        check(resolver.update(uri,values,null,null)==1)
        uri
    } catch (e:Exception) {
        resolver.delete(uri,null,null)
        throw e
    }
}

private suspend fun share(context:Context, image:Bitmap) {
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
}
