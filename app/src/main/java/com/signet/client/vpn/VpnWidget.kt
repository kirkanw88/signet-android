package com.signet.client.vpn

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.signet.client.R

class VpnWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        update(context)
    }

    companion object {
        fun update(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val component = ComponentName(context, VpnWidget::class.java)
            if (manager.getAppWidgetIds(component).isEmpty()) return
            val state = VpnState.status.value
            val active = state.tunActive || state.phase in setOf(VpnPhase.CONNECTING, VpnPhase.CONNECTED, VpnPhase.RECONNECTING)
            val views = RemoteViews(context.packageName, R.layout.vpn_widget)
            views.setTextViewText(R.id.widget_status, when(state.phase) {
                VpnPhase.CONNECTED -> if(state.proxyOnly) "Прокси подключён" else "VPN подключён"
                VpnPhase.CONNECTING, VpnPhase.RECONNECTING -> if(state.proxyOnly) "Подключение прокси…" else "Подключение…"
                VpnPhase.DISCONNECTING -> "Отключение…"
                VpnPhase.ERROR -> "Ошибка соединения"
                else -> "Отключено"
            })
            views.setTextViewText(R.id.widget_toggle, if(active) "Отключить" else "Подключить")
            val intent = Intent(context, VpnControlActivity::class.java)
                .setAction(if(active) VpnControlActivity.STOP else VpnControlActivity.START)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            views.setOnClickPendingIntent(R.id.widget_toggle, PendingIntent.getActivity(context, 42, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            manager.updateAppWidget(component, views)
        }
    }
}
