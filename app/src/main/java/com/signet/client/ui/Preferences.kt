package com.signet.client.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.signet.client.BuildConfig
import com.signet.client.MainViewModel
import com.signet.client.data.AppState
import com.signet.client.data.ConnectionLog
import com.signet.client.vpn.*
import com.signet.core.SubscriptionMetadata
import kotlinx.coroutines.*

private val Ink:Color @Composable get()=AppColors.text
private val SecondaryInk:Color @Composable get()=AppColors.muted
private val Accent:Color @Composable get()=AppColors.accent

@Composable fun Preferences(state:AppState,model:MainViewModel,subscriptions:()->Unit,servers:()->Unit,openDiagnostics:Boolean,diagnosticsHandled:()->Unit,close:()->Unit) {
    if(!BuildConfig.SIGNET_ACCOUNT){
        UniversalPreferences(state,model,openDiagnostics,diagnosticsHandled,close)
        return
    }
    var resetChoice by remember { mutableStateOf<Boolean?>(null) }
    var section by rememberSaveable { mutableStateOf("main") }
    var apps by rememberSaveable{mutableStateOf(false)}
    var probes by rememberSaveable{mutableStateOf(false)}

    var account by rememberSaveable{mutableStateOf(false)}
    var editor by remember{mutableStateOf(false)}
    var routeText by remember{mutableStateOf("")}
    val s=state.settings;val context=LocalContext.current;val scope=rememberCoroutineScope()
    var dns by remember(s.dns){mutableStateOf(s.dns)}
    var health by remember(s.connectionCheckUrl){mutableStateOf(s.connectionCheckUrl)}
    var proxyPort by remember(s.proxyPort){mutableStateOf(s.proxyPort.toString())}
    val vpn by model.vpn.collectAsStateWithLifecycle()
    val proxyAccess by VpnState.proxyAccess.collectAsStateWithLifecycle()
    var revealProxyPassword by remember(proxyAccess){mutableStateOf(false)}
    val update by model.updates.state.collectAsStateWithLifecycle()
    val report by model.diagnostic.collectAsStateWithLifecycle()
    val logLines by ConnectionLog.entries.collectAsStateWithLifecycle()
    val scroll=rememberScrollState()
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")){uri->if(uri!=null)scope.launch(Dispatchers.IO){runCatching{context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use{it.write(report)}}}}
    val exportLog=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")){uri->if(uri!=null)scope.launch(Dispatchers.IO){runCatching{context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use{it.write(ConnectionLog.export())}}}}
    LaunchedEffect(openDiagnostics){if(openDiagnostics){section="diagnostics";model.diagnostics();diagnosticsHandled()}}
    fun parentSection():String=if(!BuildConfig.SIGNET_ACCOUNT)when(section){"logs"->"diagnostics";"updates"->"about";else->"main"}else"main"
    BackHandler { if(section!="main")section=parentSection() else close() }
    LaunchedEffect(section){scroll.scrollTo(0)}
    val title=when(section){"reset"->"Сброс";"connection"->"Подключение";"routing"->"Сеть и маршрутизация";"appearance"->"Внешний вид";"subscription-options"->"Ping";"about"->"О приложении";"updates"->"Обновления";"diagnostics"->"Диагностика";"logs"->"Журнал подключения";"account"->"Аккаунт";else->"Настройки"}
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal=if(BuildConfig.SIGNET_ACCOUNT)20.dp else 14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            IconButton(onClick={if(section=="main")close()else{section=parentSection()}}){Icon(Icons.Outlined.ArrowBack,"Назад",tint=Ink)}
            Text(title,Modifier.weight(1f),fontSize=20.sp,fontWeight=FontWeight.SemiBold,color=Ink)
        }
        when(section){
            "main"->{
                SettingsCard { MenuItem(Icons.Outlined.DeleteOutline,"Сброс","Частичный или полный сброс",{section="reset"}, destructive=true) }
                    SettingsCard {
                        MenuItem(Icons.Outlined.CreditCard,"Подписки","Добавить, отсканировать QR или обновить",subscriptions)
                        MenuItem(Icons.Outlined.Public,"Серверы","Выбрать локацию и измерить задержку",servers)
                        MenuItem(Icons.Outlined.PersonOutline,"Аккаунт","Войти, купить или продлить доступ",{section="account"})
                    }
                    SettingsCard {
                        MenuItem(Icons.Outlined.VpnKey,"Соединение","Автоподключение и проверка связи",{section="connection"})
                        MenuItem(Icons.Outlined.Route,"Маршрутизация","DNS, приложения и шаблон Xray",{section="routing"})
                        MenuItem(Icons.Outlined.Palette,"Оформление","Тема, качество планеты и анимация",{section="appearance"})
                        MenuItem(Icons.Outlined.SystemUpdate,"Обновления",update.available?.let{"Доступна версия ${it.version}"}?:"Новая версия приложения",{section="updates"})
                        MenuItem(Icons.Outlined.Troubleshoot,"Диагностика","Причина ошибки и отчёт без ключей",{section="diagnostics";model.diagnostics()})
                        MenuItem(Icons.Outlined.Article,"Журнал подключения","Логирование, просмотр и экспорт",{section="logs"})
                    }
                    Text("Signet VPN ${BuildConfig.VERSION_NAME}",fontSize=14.sp,color=SecondaryInk,modifier=Modifier.padding(8.dp))
            }
            "reset"->{
                SettingsCard {
                    GlassButton(onClick={resetChoice=false},modifier=Modifier.fillMaxWidth()){Text("Частичный сброс",color=MaterialTheme.colorScheme.error)}
                    GlassButton(onClick={resetChoice=true},modifier=Modifier.fillMaxWidth()){Text("Полный сброс",color=MaterialTheme.colorScheme.error)}
                }
            }
            "connection"->{
                if(android.os.Build.VERSION.SDK_INT>=29) SettingsCard {
                    SettingsHeading("Режим подключения")
                    val editable=vpn.phase in setOf(VpnPhase.DISCONNECTED,VpnPhase.ERROR)&&!vpn.tunActive&&proxyAccess==null
                    Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        FilterChip(!s.proxyOnly,{model.save(s.copy(proxyOnly=false))},label={Text("VPN")},enabled=editable)
                        FilterChip(s.proxyOnly,{model.save(s.copy(proxyOnly=true,connectOnBoot=false))},label={Text("Proxy Only")},enabled=editable)
                    }
                    if(!editable)Text("Для смены режима отключите соединение.",fontSize=12.sp,color=SecondaryInk,modifier=Modifier.padding(8.dp))
                    if(s.proxyOnly){
                        Text("Только приложения с настроенным прокси. Остальной трафик не защищён VPN.",fontSize=13.sp,color=SecondaryInk,modifier=Modifier.padding(8.dp))
                        OutlinedTextField(proxyPort,{proxyPort=it.filter(Char::isDigit).take(5)},label={Text("Локальный порт")},singleLine=true,enabled=editable,modifier=Modifier.fillMaxWidth().padding(6.dp))
                        GlassButton(onClick={
                            val port=proxyPort.toIntOrNull()
                            if(port!=null && port in 1024..65535)model.save(s.copy(proxyPort=port))
                            else model.repository.notify("Допустимый порт: 1024–65535")
                        },enabled=editable,modifier=Modifier.fillMaxWidth().padding(6.dp)){Text("Сохранить порт")}
                    }
                    proxyAccess?.let { access->
                        Text("SOCKS5 / HTTP · 127.0.0.1:"+access.port,color=Ink,modifier=Modifier.padding(8.dp))
                        Text("Логин: "+access.username,color=Ink,modifier=Modifier.padding(horizontal=8.dp))
                        if(revealProxyPassword)SelectionContainer{Text("Пароль: "+access.password,color=Ink,modifier=Modifier.padding(8.dp))}
                        TextButton(onClick={revealProxyPassword=!revealProxyPassword}){Text(if(revealProxyPassword)"Скрыть пароль" else "Показать пароль")}
                    }
                }
                if (EngineFactory.rustAvailable) SettingsCard {
                    SettingsHeading("Сетевое ядро")
                    SettingsToggle("Rust (экспериментально)",
                        "Применяется при следующем подключении. Несовместимые профили отклоняются.",
                        s.preferRustCore) { model.save(s.copy(preferRustCore=it)) }
                }
                SettingsCard {
                    SettingsToggle("Подключаться при открытии","Использовать выбранный сервер",s.autoConnect){model.save(s.copy(autoConnect=it))}
                    if(!s.proxyOnly)SettingsToggle("Подключаться после перезагрузки","Только при ранее выданном разрешении VPN",s.connectOnBoot){model.save(s.copy(connectOnBoot=it))}
                    SettingsToggle("Обновлять GeoIP и GeoSite","Ежедневно через сеть без тарификации; при следующем подключении",s.geoAutoUpdate){model.save(s.copy(geoAutoUpdate=it))}
                    SettingsToggle("Восстанавливать соединение","При смене Wi-Fi или мобильной сети",s.reconnect){model.save(s.copy(reconnect=it))}
                    MenuItem(Icons.Outlined.Security,"Системные настройки VPN","Постоянный VPN и блокировка без VPN",{context.startActivity(Intent(AndroidSettings.ACTION_VPN_SETTINGS))})
                    if(BuildConfig.SIGNET_ACCOUNT)MenuItem(Icons.Outlined.Speed,"Настройки Ping","Режим, адрес и интервалы проверок",{probes=true})
                }
                SettingsCard {
                    SettingsHeading("Проверка подключения")
                    OutlinedTextField(health,{health=it},label={Text("HTTPS адрес")},singleLine=true,modifier=Modifier.fillMaxWidth().padding(6.dp))
                    GlassButton(onClick={if(SubscriptionMetadata.safeLink(health)!=null)model.save(s.copy(connectionCheckUrl=health))else model.repository.notify("Укажите корректный HTTPS адрес")},modifier=Modifier.fillMaxWidth().padding(6.dp)){Text("Сохранить адрес проверки")}
                }
            }
            "routing"->{
                SettingsCard {
                    SettingsHeading("Маршрутизация")
                    com.signet.core.RoutingPresets.choices.forEach { (preset,title) ->
                        Row(Modifier.fillMaxWidth().clickable { model.save(s.copy(routingPreset=preset)) }.padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically) {
                            RadioButton(s.routingPreset==preset,{model.save(s.copy(routingPreset=preset))})
                            Text(title,color=Ink,fontSize=14.sp)
                        }
                    }
                }
                SettingsCard {
                    SettingsHeading("DNS")
                    OutlinedTextField(dns,{dns=it},label={Text("Резервный DNS · IP")},singleLine=true,modifier=Modifier.fillMaxWidth().padding(6.dp))
                    GlassButton(onClick={if(com.signet.core.TemplateCompatibility.numericAddress(dns))model.save(s.copy(dns=dns))else model.repository.notify("Укажите IPv4 или IPv6 адрес")},modifier=Modifier.fillMaxWidth().padding(6.dp)){Text("Сохранить DNS")}
                }
                SettingsCard {
                    SettingsHeading("Приложения через VPN")
                    Row(Modifier.padding(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)){listOf("all" to "Все","exclude" to "Кроме","include" to "Только").forEach{(mode,label)->FilterChip(s.appMode==mode,{model.save(s.copy(appMode=mode))},label={Text(label)})}}
                    MenuItem(Icons.Outlined.Apps,"Выбрать приложения","Выбрано: ${s.packages.size}",{apps=true})
                }
                SettingsCard {

                    MenuItem(Icons.Outlined.Code,"Редактор маршрутов и DNS","Полная конфигурация Xray",{routeText=prettyJson(state.server?.config.orEmpty());editor=true},state.server!=null)
                    MenuItem(Icons.Outlined.Restore,"Восстановить профиль","Отменить локальные изменения",{scope.launch{state.server?.id?.let{model.repository.restore(it)};model.repository.notify("Исходный профиль восстановлен")}},state.server!=null)
                }
            }
            "appearance"->{
                if(!BuildConfig.SIGNET_ACCOUNT)SettingsCard {
                    SettingsHeading("Тема приложения")
                    listOf("light" to "Светлая","dark" to "Тёмная","system" to "Как на устройстве").forEach{(mode,label)->
                        Row(Modifier.fillMaxWidth().clickable{model.save(s.copy(theme=mode))}.padding(6.dp),verticalAlignment=Alignment.CenterVertically){
                            RadioButton(s.theme==mode,{model.save(s.copy(theme=mode))})
                            Text(label,Modifier.padding(start=8.dp),fontSize=15.sp,color=Ink)
                        }
                    }
                }
                SettingsCard {
                    listOf(Triple("High","Высокое качество","До 60 кадров/с"),Triple("Balanced","Баланс","До 30 кадров/с"),Triple("Battery Saver","Экономия энергии","До 10 кадров/с")).forEach{(mode,label,detail)->
                        Row(Modifier.fillMaxWidth().clickable{model.save(s.copy(graphics=mode))}.padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){RadioButton(s.graphics==mode,{model.save(s.copy(graphics=mode))});Column(Modifier.padding(start=8.dp)){Text(label,fontSize=15.sp,color=Ink)}}
                    }
                    SettingsToggle("Уменьшить движение","Спокойная анимация планеты",s.reduceMotion){model.save(s.copy(reduceMotion=it))}
                    if(!BuildConfig.SIGNET_ACCOUNT)SettingsToggle("Показывать отправку и получение","Скорость и объём трафика на главной странице",s.showTrafficRates){model.save(s.copy(showTrafficRates=it))}
                }
            }
            "updates"->{
                SettingsCard {
                    if(BuildConfig.SIGNET_ACCOUNT)SettingsToggle("Проверять автоматически","Сообщать о новой версии в приложении",s.automaticUpdates){model.save(s.copy(automaticUpdates=it))}
                    GlassButton(onClick={model.checkUpdates()},enabled=!update.checking,modifier=Modifier.fillMaxWidth().padding(6.dp)){if(update.checking)CircularProgressIndicator(Modifier.size(20.dp),strokeWidth=2.dp);Text("Проверить обновление",Modifier.padding(start=8.dp))}
                    if(update.message.isNotBlank())Text(update.message,fontSize=15.sp,lineHeight=22.sp,color=SecondaryInk,modifier=Modifier.padding(6.dp))
                }
            }
            "logs"->{

                Row(horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    GlassButton(onClick={(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(ClipData.newPlainText("Signet connection log",ConnectionLog.export()));model.repository.notify("Журнал скопирован")},enabled=logLines.isNotEmpty()){Icon(Icons.Outlined.ContentCopy,null);Text("Копировать",Modifier.padding(start=8.dp))}
                    IconButton(onClick={exportLog.launch("signet-connection-log.txt")},enabled=logLines.isNotEmpty()){Icon(Icons.Outlined.SaveAlt,"Экспорт журнала")}
                    IconButton(onClick=ConnectionLog::clear,enabled=logLines.isNotEmpty()){Icon(Icons.Outlined.DeleteOutline,"Очистить журнал")}
                }
                SettingsCard {SelectionContainer {Text(if(logLines.isEmpty())"Событий пока нет. Выполните подключение."else logLines.joinToString("\n"),fontFamily=FontFamily.Monospace,fontSize=13.sp,lineHeight=20.sp,color=Ink,modifier=Modifier.fillMaxWidth().padding(14.dp))}}
            }
            "diagnostics"->{
                if(!BuildConfig.SIGNET_ACCOUNT)SettingsCard {
                    MenuItem(Icons.Outlined.Article,"Журнал Xray и подключения",
                        "Запись, просмотр и экспорт событий",{section="logs"})
                }
                GlassButton(onClick=model::diagnostics,modifier=Modifier.fillMaxWidth()){Icon(Icons.Outlined.Troubleshoot,null);Text("Проверить соединение",Modifier.padding(start=8.dp))}
                if(report.isNotBlank()){
                    SettingsCard {SelectionContainer {Text(report,fontSize=16.sp,lineHeight=25.sp,color=Ink,modifier=Modifier.fillMaxWidth().padding(16.dp))}}
                    Row(horizontalArrangement=Arrangement.spacedBy(12.dp)){
                        GlassButton(onClick={(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(ClipData.newPlainText("Signet diagnostics",report));model.repository.notify("Отчёт скопирован")}){Icon(Icons.Outlined.ContentCopy,null);Text("Копировать",Modifier.padding(start=8.dp))}
                        IconButton(onClick={export.launch("signet-diagnostics.txt")}){Icon(Icons.Outlined.SaveAlt,"Сохранить отчёт")}
                    }
                }
            }
            "account"->if(BuildConfig.SIGNET_ACCOUNT){
                SettingsCard {
                    MenuItem(Icons.Outlined.PersonOutline,"Аккаунт Signet","Вход, покупка и продление",{account=true})
                    MenuItem(Icons.Outlined.SupportAgent,"Поддержка","Написать в Telegram",{model.openAccount("support")})
                }

            }
        }
        Spacer(Modifier.height(20.dp))
    }
    resetChoice?.let { full -> AlertDialog(onDismissRequest={resetChoice=null},title={Text(if(full)"Полный сброс?" else "Частичный сброс?")},text={Text(if(full)"Подписки и журнал будут удалены. VPN будет остановлен." else "Настройки будут восстановлены. VPN будет остановлен.")},confirmButton={TextButton(onClick={resetChoice=null;model.reset(full)}){Text("Сбросить")}},dismissButton={TextButton(onClick={resetChoice=null}){Text("Отмена")}}) }
    if(apps)ApplicationsScreen(model){apps=false}
    if(probes)ProbePreferences(model){probes=false}

    if(BuildConfig.SIGNET_ACCOUNT&&account)AccountScreen(model){account=false}
    if(editor)JsonEditor(routeText,{routeText=it},{scope.launch(Dispatchers.IO){
        if(VpnState.status.value.phase!=VpnPhase.DISCONNECTED)model.repository.notify("Для проверки остановите VPN")
        else runCatching{NativeCore.call("testXray",org.json.JSONObject().put("xrayJson",routeText));state.server?.id?.let{model.repository.edit(it,routeText)};model.repository.notify("Проверено ядром и сохранено");withContext(Dispatchers.Main){editor=false}}
            .onFailure{model.repository.notify("Конфигурация не прошла проверку")}
    }},{editor=false})
}

@Composable
private fun UniversalPreferences(
    state:AppState,model:MainViewModel,openLog:Boolean,logHandled:()->Unit,close:()->Unit
) {
    val settings=state.settings
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val update by model.updates.state.collectAsStateWithLifecycle()
    var logs by rememberSaveable { mutableStateOf(false) }
    var apps by rememberSaveable { mutableStateOf(false) }
    var probes by rememberSaveable { mutableStateOf(false) }
    var reset by rememberSaveable { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(openLog){if(openLog){logs=true;logHandled()}}
    BackHandler { if(logs)logs=false else close() }

    Column(Modifier.fillMaxSize().padding(horizontal=14.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically){
            IconButton(onClick={if(logs)logs=false else close()}){
                Icon(Icons.Outlined.ArrowBack,"Назад")
            }
            Text(if(logs)"Журнал подключения" else "Настройки",style=MaterialTheme.typography.titleLarge)
        }
        if(logs){
            val entries by ConnectionLog.entries.collectAsStateWithLifecycle()
            val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
                if(uri!=null)scope.launch(Dispatchers.IO){
                    runCatching { context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use{it.write(ConnectionLog.export())} }
                }
            }
            Row {
                TextButton(onClick={
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("Signet connection log",ConnectionLog.export()))
                    model.repository.notify("Журнал скопирован")
                },enabled=entries.isNotEmpty()){Text("Копировать")}
                TextButton(onClick={export.launch("signet-connection-log.txt")},enabled=entries.isNotEmpty()){Text("Экспорт")}
                IconButton(onClick=ConnectionLog::clear,enabled=entries.isNotEmpty()){Icon(Icons.Outlined.DeleteOutline,"Очистить журнал")}
            }
            androidx.compose.foundation.lazy.LazyColumn {
                if(entries.isEmpty())item { Text("Событий пока нет",Modifier.padding(12.dp)) }
                items(entries.size) { index ->
                    SelectionContainer {
                        Text(entries[index],Modifier.padding(horizontal=8.dp,vertical=3.dp),
                            fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }else Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(8.dp)
        ){
            SettingsCard {
                SettingsHeading("Оформление")
                ThemeCards(settings.theme) { model.save(settings.copy(theme=it)) }
            }
            SettingsCard {
                SettingsHeading("Маршрутизация")
                RoutingPresetRows(settings.routingPreset,model::saveRoutingPreset)
            }
            SettingsCard {
                MenuItem(Icons.Outlined.Apps,"Приложения","",{apps=true})
                MenuItem(Icons.Outlined.Speed,"Настройки Ping","",{probes=true})
                SettingsToggle("Автоподключение","",settings.autoConnect||settings.connectOnBoot) {
                    model.save(settings.copy(autoConnect=it,connectOnBoot=it))
                }
            }
            SettingsCard {
                MenuItem(Icons.Outlined.SystemUpdate,if(update.checking)"Проверяем обновления…" else "Проверить обновления","",
                    {model.checkUpdates()},enabled=!update.checking)
                MenuItem(Icons.Outlined.Article,"Журнал подключения","",{logs=true})
            }
            SettingsCard {
                MenuItem(Icons.Outlined.Restore,"Частичный сброс","",{reset=false},destructive=true)
                MenuItem(Icons.Outlined.DeleteOutline,"Полный сброс","",{reset=true},destructive=true)
            }
            Text("Версия ${BuildConfig.VERSION_NAME}",Modifier.padding(horizontal=8.dp,vertical=12.dp),
                color=SecondaryInk,style=MaterialTheme.typography.bodySmall)
        }
    }
    if(apps)ApplicationsScreen(model){apps=false}
    if(probes)ProbePreferences(model){probes=false}
    reset?.let { full ->
        AlertDialog(onDismissRequest={reset=null},title={Text(if(full)"Полный сброс?" else "Частичный сброс?")},
            text={Text(if(full)"Подписки и журнал будут удалены." else "Настройки будут восстановлены.")},
            confirmButton={TextButton(onClick={reset=null;model.reset(full)}){Text("Сбросить")}},
            dismissButton={TextButton(onClick={reset=null}){Text("Отмена")}})
    }
}

@Composable
private fun ThemeCards(value:String,select:(String)->Unit){
    Row(Modifier.fillMaxWidth().selectableGroup().padding(horizontal=4.dp,vertical=4.dp),
        horizontalArrangement=Arrangement.spacedBy(6.dp)){
        for((key,label) in listOf("light" to "Светлое","dark" to "Тёмное","system" to "Системное")){
            val selected=value==key
            val border by animateColorAsState(if(selected)Accent else AppColors.border,tween(160),label="theme border")
            val fill by animateColorAsState(if(selected)AppColors.tint else AppColors.surface,tween(160),label="theme fill")
            Surface(Modifier.weight(1f),shape=RoundedCornerShape(10.dp),color=fill,border=BorderStroke(1.dp,border)){
                Column(Modifier.fillMaxWidth().selectable(selected,role=Role.RadioButton,onClick={select(key)})
                    .padding(horizontal=4.dp,vertical=6.dp),horizontalAlignment=Alignment.CenterHorizontally){
                    Box(Modifier.fillMaxWidth().height(40.dp)){
                        ThemePreview(key,Modifier.matchParentSize().padding(horizontal=8.dp,vertical=2.dp))
                        if(selected)Icon(Icons.Outlined.Check,null,Modifier.align(Alignment.TopEnd).size(14.dp),tint=Accent)
                    }
                    Text(label,style=MaterialTheme.typography.labelSmall,
                        textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun ThemePreview(mode:String,modifier:Modifier){
    Canvas(modifier){
        val w=size.width
        val h=size.height
        fun paint(dark:Boolean){
            val bg=if(dark)Color(0xFF101318) else Color(0xFFF3F5F7)
            val surface=if(dark)Color(0xFF1B2028) else Color(0xFFFCFCFD)
            val accent=if(dark)Color(0xFF92ACC8) else Color(0xFF435F7D)
            drawRect(bg)
            drawRect(accent,Offset(w*.18f,h*.18f),Size(w*.31f,h*.08f))
            drawCircle(accent.copy(alpha=.65f),h*.17f,Offset(w*.5f,h*.48f))
            drawRect(surface,Offset(w*.12f,h*.72f),Size(w*.76f,h*.17f))
            drawRect(accent,Offset(w*.25f,h*.78f),Size(w*.5f,h*.05f))
        }
        when(mode){
            "system" -> {
                clipRect(right=w/2){paint(false)}
                clipRect(left=w/2){paint(true)}
            }
            else -> paint(mode=="dark")
        }
    }
}

@Composable
private fun RoutingPresetRows(value:String,select:(String)->Unit){
    val icons=linkedMapOf("subscription" to Icons.Outlined.CreditCard,"all" to Icons.Outlined.Shield,
        "except_ru" to Icons.Outlined.Public,"needed" to Icons.Outlined.Route)
    Column(Modifier.selectableGroup()){
        if(value=="custom")Text("Сохранённый пресет",color=SecondaryInk,style=MaterialTheme.typography.labelSmall,
            modifier=Modifier.padding(horizontal=8.dp,vertical=3.dp))
        for((key,icon) in icons){
            val selected=value==key
            val fill by animateColorAsState(if(selected)AppColors.tint else Color.Transparent,tween(160),label="route fill")
            val shape=RoundedCornerShape(9.dp)
            Surface(shape=shape,color=fill){
                Row(Modifier.fillMaxWidth().heightIn(min=44.dp).selectable(selected,role=Role.RadioButton,onClick={select(key)})
                    .padding(horizontal=8.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(9.dp)){
                    Icon(icon,null,Modifier.size(18.dp),tint=if(selected)Accent else SecondaryInk)
                    Text(com.signet.core.RoutingPresets.choices.getValue(key),Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
                    Box(Modifier.size(18.dp)){
                        if(selected)Icon(Icons.Outlined.Check,null,tint=Accent)
                    }
                }
            }
        }
    }
}

@Composable private fun SettingsCard(content:@Composable ColumnScope.()->Unit){
    Surface(shape=RoundedCornerShape(if(BuildConfig.SIGNET_ACCOUNT)22.dp else 14.dp),color=AppColors.surface,border=BorderStroke(1.dp,AppColors.border),modifier=Modifier.fillMaxWidth()){
        Column(Modifier.padding(if(BuildConfig.SIGNET_ACCOUNT)6.dp else 3.dp),content=content)
    }
}
@Composable private fun SettingsHeading(text:String){Text(text,fontSize=16.sp,fontWeight=FontWeight.SemiBold,color=Ink,modifier=Modifier.padding(6.dp))}
@Composable private fun MenuItem(icon:ImageVector,title:String,subtitle:String,onClick:()->Unit,enabled:Boolean=true,destructive:Boolean=false){
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable(enabled=enabled,onClick=onClick).padding(horizontal=if(BuildConfig.SIGNET_ACCOUNT)12.dp else 8.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(if(BuildConfig.SIGNET_ACCOUNT)14.dp else 9.dp)){
        Box(Modifier.size(if(BuildConfig.SIGNET_ACCOUNT)42.dp else 34.dp).background(AppColors.tint,RoundedCornerShape(if(BuildConfig.SIGNET_ACCOUNT)14.dp else 10.dp)),contentAlignment=Alignment.Center){Icon(icon,null,tint=if(destructive)MaterialTheme.colorScheme.error else Accent,modifier=Modifier.size(if(BuildConfig.SIGNET_ACCOUNT)23.dp else 19.dp))}
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(if(BuildConfig.SIGNET_ACCOUNT)4.dp else 2.dp)){Text(title,fontSize=if(BuildConfig.SIGNET_ACCOUNT)17.sp else 15.sp,lineHeight=if(BuildConfig.SIGNET_ACCOUNT)23.sp else 20.sp,fontWeight=FontWeight.Medium,color=if(destructive)MaterialTheme.colorScheme.error else Ink)}
        if(enabled)Icon(Icons.Outlined.ChevronRight,null,tint=SecondaryInk,modifier=Modifier.size(20.dp))
    }
}
@Composable private fun SettingsToggle(title:String,subtitle:String,value:Boolean,onChange:(Boolean)->Unit){
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable{onChange(!value)}.padding(horizontal=8.dp,vertical=2.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(if(BuildConfig.SIGNET_ACCOUNT)12.dp else 8.dp)){
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(if(BuildConfig.SIGNET_ACCOUNT)4.dp else 2.dp)){Text(title,fontSize=if(BuildConfig.SIGNET_ACCOUNT)17.sp else 15.sp,lineHeight=if(BuildConfig.SIGNET_ACCOUNT)23.sp else 20.sp,fontWeight=FontWeight.Medium,color=Ink)}
        Switch(value,onChange)
    }
}
