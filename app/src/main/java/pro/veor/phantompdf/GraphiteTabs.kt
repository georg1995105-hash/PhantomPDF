package pro.veor.phantompdf

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private val tabs = listOf("Документы" to R.drawable.ic_pdf_outline, "Сканер" to R.drawable.ic_scan_tab,
    "Инструменты" to R.drawable.ic_tools_tab, "Заметки" to R.drawable.ic_notes)

@Composable
internal fun GraphiteTabs(section: Int, onTab: (Int) -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(color=c.surfaceContainerLow) {
        Column(horizontalAlignment=Alignment.CenterHorizontally,modifier=Modifier.fillMaxWidth()) {
            HorizontalDivider(color=c.outlineVariant)
            Row(Modifier.widthIn(max=620.dp).fillMaxWidth().selectableGroup().padding(horizontal=4.dp,vertical=4.dp)) {
                tabs.forEachIndexed { index, (label, icon) ->
                    val active=index==section
                    val ink=if(active)c.primary else c.onSurfaceVariant
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).selectable(active,role=Role.Tab,onClick={if(!active)onTab(index)}).heightIn(min=54.dp).padding(vertical=2.dp),
                        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                        Surface(color=if(active)c.primaryContainer else c.surfaceContainerLow,shape=RoundedCornerShape(10.dp)) {
                            Box(Modifier.size(44.dp,25.dp),contentAlignment=Alignment.Center){Icon(painterResource(icon),null,Modifier.size(20.dp),tint=ink)}
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(label,style=MaterialTheme.typography.labelSmall,color=ink,maxLines=2,overflow=TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
