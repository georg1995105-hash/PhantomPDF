package pro.veor.phantompdf

import android.content.Intent
import android.net.Uri
import android.widget.Toast

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext

@Composable
fun SettingsScreen(store:Store,onBack:()->Unit) {
    BackHandler(onBack=onBack)
    var about by remember {mutableStateOf(false)}
    val context=LocalContext.current
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {TextButton(onClick=onBack){Text("‹")};Text("Настройки",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)}
        Text("Оформление",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
        Card(shape=RoundedCornerShape(14.dp),border=BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface),modifier=Modifier.fillMaxWidth()) {
            listOf(Triple("modern","Graphite Modern",Color(0xFFA9C5FA)),Triple("system","Системная",MaterialTheme.colorScheme.primary),Triple("navy","Тёмно-синяя",Color(0xFFAFC8FF)),Triple("forest","Тёмно-зелёная",Color(0xFFB2DFBF)),Triple("graphite","Графитовая",Color(0xFFC5C9CF)),Triple("amoled","AMOLED",Color(0xFFDADADA)),Triple("light","Светлая",Color(0xFF365F9D)),Triple("sepia","Сепия",Color(0xFF77543A))).forEach {(key,label,color)->
                Row(Modifier.fillMaxWidth().clickable{store.setThemeMode(key)}.padding(horizontal=16.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(30.dp).border(1.dp,color,CircleShape),contentAlignment=Alignment.Center){Box(Modifier.size(14.dp).background(color,CircleShape))}
                    Text(label,Modifier.weight(1f),style=MaterialTheme.typography.bodyLarge)
                    if(store.theme==key)Text("✓",color=MaterialTheme.colorScheme.primary)
                }
            }
        }
        Card(shape=RoundedCornerShape(14.dp),border=BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface),modifier=Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Убирать белые поля",style=MaterialTheme.typography.bodyLarge)
                    Text("Подгонять содержимое при открытии PDF",style=MaterialTheme.typography.bodySmall)
                }
                Switch(store.trimWhiteMargins,store::updateTrimWhiteMargins)
            }
        }
        Card(shape=RoundedCornerShape(14.dp),border=BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface),modifier=Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Обновления приложения",style=MaterialTheme.typography.titleMedium)
                if (!BuildConfig.RUSTORE_BUILD) {
                    UpdateControls()
                } else {
                    Text("Обновления предоставляет RuStore",style=MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick={
                        val page="apps.rustore.ru/app/${context.packageName}"
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("rustore://$page")))
                        } catch (_: Exception) {
                            try {
                                context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://www.rustore.ru/catalog/app/${context.packageName}")))
                            } catch (_: Exception) {
                                Toast.makeText(context,"Не удалось открыть RuStore",Toast.LENGTH_SHORT).show()
                            }
                        }
                    }) { Text("Проверить в RuStore") }
                }
                HorizontalDivider(Modifier.padding(vertical=12.dp))
                TextButton(onClick={about=true}){Text("О приложении")}
            }
        }
    }
    if(about) AlertDialog(onDismissRequest={about=false},title={Text("PDF Pro")},text={Text("Версия ${Updates(context).installedName}\nОфлайн-чтение PDF и локальная обработка документов.")},confirmButton={TextButton(onClick={about=false}){Text("Закрыть")}})
}
