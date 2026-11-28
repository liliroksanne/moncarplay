package com.lilyroksanne.mon

import android.app.Activity
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings

class MonHome : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val openDashboard = Runnable {
        startActivity(Intent(this, Skull::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val splash = CyberBootOverlay(this).apply {
            pushStep(12, "Iniciando Mon…")
            addRecoveryButton(
                onTap = { handler.removeCallbacks(openDashboard); handler.postDelayed(openDashboard, 3_000) },
                onRecovery = {
                    handler.removeCallbacks(openDashboard)
                    disableHome(this@MonHome)
                    finish()
                }
            )
        }
        setContentView(splash)
    }

    override fun onResume() {
        super.onResume()
        handler.postDelayed(openDashboard, 3_000)
    }

    override fun onPause() {
        handler.removeCallbacks(openDashboard)
        super.onPause()
    }

    companion object {
        fun isDefault(context: Context): Boolean =
            context.packageManager.resolveActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                PackageManager.MATCH_DEFAULT_ONLY
            )?.activityInfo?.packageName == context.packageName

        fun disableHome(activity: Activity) {
            activity.packageManager.setComponentEnabledSetting(
                ComponentName(activity, MonHome::class.java),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP
            )
            showHomeSettings(activity)
        }

        fun setHomeEnabled(context: Context, enabled: Boolean) {
            val state = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context, MonHome::class.java), state, PackageManager.DONT_KILL_APP
            )
        }

        fun chooseHomeIntent(context: Context): Intent {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val roles = context.getSystemService(RoleManager::class.java)
                if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_HOME)) {
                    return roles.createRequestRoleIntent(RoleManager.ROLE_HOME)
                }
            }
            return Intent(Settings.ACTION_HOME_SETTINGS)
        }

        private fun showHomeSettings(activity: Activity) {
            val context = activity.applicationContext
            runCatching {
                context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }
    }
}
