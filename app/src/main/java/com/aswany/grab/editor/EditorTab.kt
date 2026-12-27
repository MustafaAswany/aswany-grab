package com.aswany.grab.editor

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import com.aswany.grab.Brand
import com.aswany.grab.BrandLight
import com.aswany.grab.Header
import com.aswany.grab.Muted
import com.aswany.grab.Surface1
import com.aswany.grab.Surface2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The editor's place in the main screen: start something new, or go on with an earlier project. */
@Composable
fun EditorTab() {
    val ctx = LocalContext.current
    var projects by remember { mutableStateOf<List<Project>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }
    var deleting by remember { mutableStateOf<Project?>(null) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(reload) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { projects = withContext(Dispatchers.IO) { Projects.list(ctx) } }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(30)) { uris ->
        if (uris.isNotEmpty()) EditorActivity.create(ctx, uris.map { it.toString() })
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Header("المحرر", "قص، ادمج، حط صورة أو نص أو أغنية على الفيديو") }
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Brand)
                    .clickable { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }.padding(vertical = 26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(Color.White), Alignment.Center) { Icon(Icons.Rounded.Add, null, tint = Brand, modifier = Modifier.size(30.dp)) }
                Spacer(Modifier.height(10.dp))
                Text("مشروع جديد", fontWeight = FontWeight.Black, fontSize = 18.sp, color = Color.White)
                Text("اختار فيديو أو أكتر، أو صور", fontSize = 13.sp, color = Color.White.copy(.8f))
            }
        }
        if (projects.isNotEmpty()) item { Text("مشاريعك", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp)) }
        items(projects, key = { it.id }) { p ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Surface1).clickable { EditorActivity.open(ctx, p.id) }.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(width = 92.dp, height = 58.dp).clip(RoundedCornerShape(10.dp)).background(Surface2)) {
                    AsyncImage(Projects.cover(ctx, p.id), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1)
                    Text("${clock(p.lenMs)}  ·  ${if (p.clips.size == 1) "مقطع واحد" else "${p.clips.size} مقاطع"}", color = Muted, fontSize = 12.sp)
                }
                IconButton({ deleting = p }) { Icon(Icons.Rounded.Delete, "امسح المشروع", tint = Muted) }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }

    deleting?.let { p ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("تمسح المشروع؟") },
            text = { Text("هيتمسح التعديل بس. الفيديوهات الأصلية واللي صدّرته هيفضلوا في الاستوديو.", color = Muted) },
            confirmButton = { TextButton({ Projects.delete(ctx, p.id); deleting = null; projects = projects - p; reload++ }) { Text("امسح", color = BrandLight) } },
            dismissButton = { TextButton({ deleting = null }) { Text("لأ", color = Muted) } },
            containerColor = Surface1,
        )
    }
}
