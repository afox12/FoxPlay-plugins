package com.github.tvbox.osc.mobile.ext.mpv

import android.content.Context
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SmartDisplay
import com.github.tvbox.osc.mobile.extension.ExtensionRegistry
import com.github.tvbox.osc.mobile.extension.MobileExtension
import com.github.tvbox.osc.mobile.extension.SettingsEntry
import com.github.tvbox.osc.mobile.ui.player.PlaybackPrefs
import com.github.tvbox.osc.mobile.ui.settings.SettingsTint
import com.github.tvbox.osc.util.PlayerHelper
import xyz.doikki.videoplayer.player.PlayerFactory

/**
 * 内置 MPV 播放内核扩展插件：
 * - 启动即向宿主 PlayerHelper 注册 Engine 3 ("MPV播放器")；
 * - 通过 SONAME 隔离实现与 Media3 (EXO) / IJK 同进程零冲突共存，同时支持在播放设置中切换「共存 / 仅开启 MPV / 仅开启 IJK」。
 */
class PluginEntry : MobileExtension {

    private val factory = object : PlayerFactory<MpvMediaPlayer>() {
        override fun createPlayer(context: Context): MpvMediaPlayer = MpvMediaPlayer(context)
    }

    override fun register(registry: ExtensionRegistry) {
        PlayerHelper.registerMpvPlayerFactory(factory)

        registry.onAppStart {
            PlayerHelper.registerMpvPlayerFactory(factory)
        }

        registry.settingsEntry(
            SettingsEntry(
                id = "mpv.kernel",
                group = "播放扩展",
                title = "MPV 播放内核",
                icon = Icons.Rounded.SmartDisplay,
                iconColor = SettingsTint.Indigo,
                order = 20,
                value = {
                    when {
                        !PlayerHelper.isMpvEnabled() -> "已按互斥策略停用"
                        PlaybackPrefs.engine == PlayerHelper.PLAY_TYPE_MPV -> "当前默认内核 · libplacebo"
                        else -> "已安装就绪 (可随时切换)"
                    }
                },
                onClick = { _ ->
                    val app = com.github.tvbox.osc.base.App.getInstance()
                    if (!PlayerHelper.isMpvEnabled()) {
                        PlaybackPrefs.mpvIjkPolicy = 1 // 切换到开启 MPV
                    }
                    PlaybackPrefs.engine = PlayerHelper.PLAY_TYPE_MPV
                    Toast.makeText(app, "已将默认点播内核切换为 MPV 播放器", Toast.LENGTH_SHORT).show()
                },
            ),
        )
    }
}
