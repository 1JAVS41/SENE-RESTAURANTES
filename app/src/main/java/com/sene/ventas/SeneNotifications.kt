package com.sene.ventas

import android.app.Activity
import android.app.ActivityManager
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AlertDialog
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

/**
 * Avisos de SENE VENTAS (orden del dueño 2026-12-03 19:06 y 19:08 CST:
 * que las dos apps muestren notificaciones de lo más importante, y que
 * SENE VENTAS avise también cuando sea hora de cerrar turno).
 *
 * Son solo estos 3 avisos, nada más:
 *  1. El patrón APROBÓ el préstamo o el consumo del trabajador.
 *  2. El patrón RECHAZÓ el préstamo o el consumo del trabajador.
 *  3. Ya es hora de cerrar el turno.
 *
 * Cómo llega cada uno (con FCM, que sí existe en VENTAS y funciona:
 * el token se registra con SeneFcmService y el servidor avisa con
 * type=sync; ver SeneFcmService y SyncTransport):
 *  - 1 y 2 salen cuando VENTAS se entera de la decisión por el camino
 *    inverso que ya existe (SyncTransport.pullReverseProfiles, después
 *    de mandar un reporte o al abrir MIS SOLICITUDES) o por FCM con la
 *    app cerrada. Si el permiso de avisos aún no está dado, la decisión
 *    queda guardada como pendiente y se muestra en cuanto se dé el
 *    permiso (ver flushPendingNotifications).
 *  - 3 se programa con AlarmManager cuando inicia el turno, para la
 *    hora de salida del turno (inicio + horas de jornada, HOR).
 *    Solo suena si hay un turno abierto; al cerrar el turno se
 *    cancela. Si el teléfono se reinicia, la alarma se vuelve a
 *    programar sola con el receptor de arranque (BootReceiver) y
 *    también cuando se abre la app con el turno abierto.
 *
 * Sin repeticiones: cada decisión se avisa una sola vez (por id de
 * solicitud y por aprobado/rechazado) y el cierre una sola vez por
 * turno. Si algo falla, nunca se rompe la app: todo va en try/catch.
 */
object SeneNotifications {

    /** Código del permiso de avisos en MainActivity.onRequestPermissionsResult.
     * 8203: el 8202 es solo para el permiso Bluetooth (A15). */
    const val NOTIFICATION_PERMISSION_REQUEST = 8203

    private const val CHANNEL_ID = "sene_avisos"
    private const val PREFS = "sene_notificaciones_v1"
    private const val KEY_PERMISSION_ASKED = "permiso_preguntado"
    private const val KEY_PENDING_DECISIONS = "decisiones_pendientes"
    private const val KEY_PENDING_CLOSE = "cierre_pendiente"
    private const val KEY_ALARM_SHIFT = "alarma_turno"
    private const val KEY_ALARM_END = "alarma_fin"
    private const val ALARM_REQUEST = 9101
    private const val CLOSE_NOTIFICATION_ID = 9001
    private const val DECISION_ID_BASE = 100000
    private const val DECISION_ID_MAX = 2000
    private const val KEY_DECISION_ID_SEQ = "decision_id_seq"

    private fun prefs(c: Context) =
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** ¿Se pueden mostrar avisos ahora? Antes de Android 13 no se pide permiso. */
    fun canPostNotifications(c: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        return ContextCompat.checkSelfPermission(
            c.applicationContext,
            android.Manifest.permission.POST_NOTIFICATIONS
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    /** Crea el canal de avisos (solo Android 8 en adelante; sin canal no suena nada).
     * Importancia ALTA (M34): el aviso de cierre debe verse y sonar aunque el
     * teléfono esté en uso. La importancia de un canal ya creado no se puede
     * subir, así que si el canal existe con importancia menor se borra y se
     * vuelve a crear con ALTA. */
    fun ensureChannel(c: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        try {
            val manager = c.applicationContext.getSystemService(NotificationManager::class.java)
                ?: return
            val existing = manager.getNotificationChannel(CHANNEL_ID)
            if (existing != null && existing.importance >= NotificationManager.IMPORTANCE_HIGH) return
            if (existing != null) manager.deleteNotificationChannel(CHANNEL_ID)
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Avisos de SENE",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply { description = "Avisos sobre tus solicitudes y tu turno." }
            )
        } catch (_: Exception) {
        }
    }

    // ---------- Pantalla de trabajo en primer plano (M33) ----------

    @Volatile private var workScreenResumed = false
    @Volatile private var lifecycleRegistered = false

    /**
     * ¿Está la pantalla de trabajo (MainActivity) en primer plano? Si lo
     * está, el diálogo "JORNADA LABORAL TERMINADA" ya cubre el aviso de
     * cierre y la notificación no se publica (M33). Se sabe por los
     * callbacks de ciclo de vida de la app y, como respaldo para el caso
     * en que la pantalla ya estaba abierta antes de registrarlos, por la
     * tarea en primer plano de esta misma app.
     */
    fun isWorkScreenForeground(c: Context): Boolean {
        try {
            ensureLifecycleTracking(c.applicationContext)
            if (workScreenResumed) return true
            val am = c.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return false
            @Suppress("DEPRECATION")
            val tasks = try { am.getRunningTasks(1) } catch (_: Exception) { null } ?: return false
            val top = tasks.firstOrNull()?.topActivity?.className ?: return false
            return top == MainActivity::class.java.name
        } catch (_: Exception) {
            return false
        }
    }

    private fun ensureLifecycleTracking(appContext: Context) {
        if (lifecycleRegistered) return
        try {
            val app = appContext as? Application ?: return
            synchronized(this) {
                if (lifecycleRegistered) return
                app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                    override fun onActivityResumed(activity: Activity) {
                        if (activity is MainActivity) workScreenResumed = true
                    }
                    override fun onActivityPaused(activity: Activity) {
                        if (activity is MainActivity) workScreenResumed = false
                    }
                    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
                    override fun onActivityStarted(activity: Activity) {}
                    override fun onActivityStopped(activity: Activity) {}
                    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
                    override fun onActivityDestroyed(activity: Activity) {}
                })
                lifecycleRegistered = true
            }
        } catch (_: Exception) {
        }
    }

    private fun decisionKey(entryId: String, approved: Boolean) =
        "decision:$entryId:${if (approved) "A" else "R"}"

    // L45 (auditoria 2026-12-07): el ID de aviso de decision ya no usa
    // hashCode() (dos entryId podian colisionar y un aviso pisaba al
    // otro). ID secuencial por evento, como SeneAdmin: base 100000 +
    // secuencia guardada (tope 2000, se reutiliza en ciclo); cada
    // decision guarda su ID para que siempre sea el mismo.
    private fun decisionNotificationId(c: Context, entryId: String, approved: Boolean): Int {
        val p = prefs(c)
        val key = "decision_id:" + decisionKey(entryId, approved)
        val existing = p.getInt(key, 0)
        if (existing != 0) return existing
        val seq = p.getInt(KEY_DECISION_ID_SEQ, 0)
        val id = DECISION_ID_BASE + (seq % DECISION_ID_MAX)
        p.edit().putInt(key, id).putInt(KEY_DECISION_ID_SEQ, seq + 1).apply()
        return id
    }

    private fun decisionText(isLoan: Boolean, approved: Boolean): String = when {
        isLoan && approved -> "Tu préstamo fue aprobado."
        isLoan && !approved -> "Tu préstamo fue rechazado."
        !isLoan && approved -> "Tu consumo fue aprobado."
        else -> "Tu consumo fue rechazado."
    }

    private fun postDecision(c: Context, entryId: String, isLoan: Boolean, approved: Boolean) {
        val app = c.applicationContext
        ensureChannel(app)
        // L49 (auditoria 2026-12-07): sin CLEAR_TASK: mataba la pantalla
        // de trabajo con el turno abierto; al pulsar Atras desde MIS
        // SOLICITUDES se salia de la app. Como SeneAdmin: CLEAR_TOP.
        val intent = Intent(app, PayrollLoanRequestsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val notificationId = decisionNotificationId(app, entryId, approved)
        val pending = PendingIntent.getActivity(
            app, notificationId, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.logo_sene_pv)
            .setContentTitle("SENE VENTAS")
            .setContentText(decisionText(isLoan, approved))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        (app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
            ?.notify(notificationId, notification)
    }

    private fun postCloseTime(c: Context, shiftId: String) {
        val app = c.applicationContext
        ensureChannel(app)
        // L49 (auditoria 2026-12-07): sin CLEAR_TASK, igual que el aviso
        // de decision: no se mata la pantalla de trabajo (CLEAR_TOP).
        val intent = Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(
            app, CLOSE_NOTIFICATION_ID, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.logo_sene_pv)
            .setContentTitle("SENE VENTAS")
            .setContentText("Ya es hora de cerrar tu turno.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        (app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
            ?.notify(CLOSE_NOTIFICATION_ID, notification)
    }

    /**
     * Avisa una sola vez que el patrón decidió sobre un préstamo o un
     * consumo. Se llama desde SyncTransport.pullReverseProfiles cuando
     * la decisión se aplicó bien. Si el permiso de avisos aún no está
     * dado, la decisión queda guardada como pendiente (sin marcarse
     * como avisada) y se muestra cuando se dé el permiso.
     */
    fun notifyDecision(c: Context, entryId: String, isLoan: Boolean, approved: Boolean) {
        if (entryId.isBlank()) return
        try {
            val p = prefs(c)
            if (p.getBoolean(decisionKey(entryId, approved), false)) return
            if (!canPostNotifications(c)) {
                val pending = p.getStringSet(KEY_PENDING_DECISIONS, emptySet())?.toMutableSet()
                    ?: mutableSetOf()
                pending.add("$entryId|${if (isLoan) "PR" else "CO"}|${if (approved) "A" else "R"}")
                p.edit().putStringSet(KEY_PENDING_DECISIONS, pending).apply()
                return
            }
            postDecision(c, entryId, isLoan, approved)
            p.edit().putBoolean(decisionKey(entryId, approved), true).apply()
        } catch (_: Exception) {
        }
    }

    /**
     * Avisa una sola vez que ya es hora de cerrar el turno. Se llama
     * desde ShiftEndReceiver cuando suena la alarma. Si el permiso de
     * avisos aún no está dado, el turno queda guardado como pendiente
     * y se avisa cuando se dé el permiso (si el turno sigue abierto).
     */
    fun notifyCloseTime(c: Context, shiftId: String) {
        if (shiftId.isBlank()) return
        try {
            val p = prefs(c)
            if (p.getBoolean("close:$shiftId", false)) return
            if (!canPostNotifications(c)) {
                p.edit().putString(KEY_PENDING_CLOSE, shiftId).apply()
                return
            }
            // M33: con la pantalla de trabajo en primer plano no se
            // publica el aviso: el diálogo "JORNADA LABORAL TERMINADA"
            // ya está cubriendo ese caso. Se marca como avisado para
            // no volver a sonar después.
            if (isWorkScreenForeground(c)) {
                p.edit().putBoolean("close:$shiftId", true).remove(KEY_PENDING_CLOSE).apply()
                return
            }
            postCloseTime(c, shiftId)
            p.edit().putBoolean("close:$shiftId", true).remove(KEY_PENDING_CLOSE).apply()
        } catch (_: Exception) {
        }
    }

    /** Muestra los avisos que quedaron pendientes por falta de permiso, si ya se puede. */
    fun flushPendingNotifications(c: Context) {
        try {
            val app = c.applicationContext
            if (!canPostNotifications(app)) return
            val p = prefs(app)
            val pending = p.getStringSet(KEY_PENDING_DECISIONS, emptySet())?.toList() ?: emptyList()
            // B32: una entrada mal formada ya no se tira en silencio:
            // se registra y se conserva, para que no se pierda sin
            // dejar rastro.
            val malformed = mutableListOf<String>()
            for (item in pending) {
                val parts = item.split("|")
                if (parts.size != 3) {
                    Log.w("SeneNotifications", "Aviso pendiente con formato inválido: $item")
                    malformed.add(item)
                    continue
                }
                val entryId = parts[0]
                val isLoan = parts[1] == "PR"
                val approved = parts[2] == "A"
                if (p.getBoolean(decisionKey(entryId, approved), false)) continue
                postDecision(app, entryId, isLoan, approved)
                p.edit().putBoolean(decisionKey(entryId, approved), true).apply()
            }
            if (pending.isNotEmpty()) {
                if (malformed.isEmpty()) p.edit().remove(KEY_PENDING_DECISIONS).apply()
                else p.edit().putStringSet(KEY_PENDING_DECISIONS, malformed.toSet()).apply()
            }
            val pendingClose = p.getString(KEY_PENDING_CLOSE, null)
            if (!pendingClose.isNullOrBlank()) {
                val shift = Store.shift(app)
                val end = shift?.let { shiftEndMillis(it) } ?: 0L
                if (shift != null && shift.optString("shiftId") == pendingClose &&
                    shift.optLong("closingTs", 0L) == 0L &&
                    System.currentTimeMillis() >= end
                ) {
                    // M33: con la pantalla de trabajo en primer plano
                    // no se publica el aviso (el diálogo ya cubre el
                    // caso); se marca como avisado y se quita el pendiente.
                    if (isWorkScreenForeground(app)) {
                        p.edit().putBoolean("close:$pendingClose", true)
                            .remove(KEY_PENDING_CLOSE).apply()
                    } else {
                        postCloseTime(app, pendingClose)
                        p.edit().putBoolean("close:$pendingClose", true)
                            .remove(KEY_PENDING_CLOSE).apply()
                    }
                } else if (shift == null || shift.optString("shiftId") != pendingClose) {
                    p.edit().remove(KEY_PENDING_CLOSE).apply()
                }
            }
        } catch (_: Exception) {
        }
    }

    /**
     * Pregunta el permiso de avisos UNA sola vez, con palabras
     * sencillas, la primera vez que un aviso se podría mostrar. Solo
     * en Android 13 en adelante (antes no se pide permiso). Si el
     * trabajador dice que no, la app sigue igual: solo no muestra
     * avisos. La respuesta llega a onNotificationPermissionResult.
     */
    fun maybeAskForNotificationPermission(activity: Activity) {
        try {
            if (Build.VERSION.SDK_INT < 33) return
            if (activity.isFinishing) return
            val p = prefs(activity)
            if (p.getBoolean(KEY_PERMISSION_ASKED, false)) return
            if (canPostNotifications(activity)) return
            p.edit().putBoolean(KEY_PERMISSION_ASKED, true).apply()
            AlertDialog.Builder(activity)
                .setTitle("Avisos de SENE")
                .setMessage(
                    "¿Quieres que SENE te avise en este teléfono cuando el patrón " +
                        "apruebe o rechace tu préstamo o tu consumo, y cuando sea " +
                        "hora de cerrar tu turno? Puedes cambiarlo después en los " +
                        "ajustes del teléfono."
                )
                .setPositiveButton("Sí, avísame") { _, _ ->
                    try {
                        activity.requestPermissions(
                            arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                            NOTIFICATION_PERMISSION_REQUEST
                        )
                    } catch (_: Exception) {
                    }
                }
                .setNegativeButton("Ahora no", null)
                .show()
        } catch (_: Exception) {
        }
    }

    /** Respuesta al permiso de avisos: si lo dieron, mostrar lo pendiente. */
    fun onNotificationPermissionResult(activity: Activity, granted: Boolean) {
        if (granted) {
            try {
                flushPendingNotifications(activity)
            } catch (_: Exception) {
            }
        }
    }

    // ---------- Aviso de cierre de turno ----------

    /**
     * Hora en que termina el turno: la guardada al iniciar el turno
     * (inicio + horas de jornada, HOR) o, si no está, inicio + horas.
     * Es la misma cuenta que usa MainActivity para MI JORNADA LABORAL.
     * Pura salvo leer el JSONObject del turno.
     */
    fun shiftEndMillis(shift: JSONObject): Long {
        val start = shift.optLong("startTs", 0L)
        if (start <= 0L) return 0L
        val savedEnd = shift.optLong("expectedEndTs", 0L)
        if (savedEnd > 0L) return savedEnd
        val hours = shift.optInt("workHours", 0).takeIf { it in 1..24 } ?: 8
        return start + hours * 3600000L
    }

    private fun alarmIntent(c: Context, shiftId: String, endTs: Long): Intent =
        Intent(c.applicationContext, ShiftEndReceiver::class.java)
            .putExtra("shiftId", shiftId)
            .putExtra("endTs", endTs)

    private fun alarmPendingIntent(c: Context, shiftId: String, endTs: Long): PendingIntent? {
        return try {
            PendingIntent.getBroadcast(
                c.applicationContext, ALARM_REQUEST, alarmIntent(c, shiftId, endTs),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Programa el aviso de cierre para la hora de salida del turno.
     * Usa alarma exacta si el teléfono lo permite; si el permiso de
     * alarma exacta está negado (Android 12 en adelante), usa alarma
     * no exacta, que suena cerca de la hora. Nunca rompe la app.
     */
    fun scheduleShiftEnd(c: Context, shift: JSONObject) {
        try {
            val app = c.applicationContext
            val shiftId = shift.optString("shiftId").orEmpty()
            val end = shiftEndMillis(shift)
            if (shiftId.isBlank() || end <= 0L) return
            if (end <= System.currentTimeMillis()) return
            cancelShiftEnd(app)
            val pending = alarmPendingIntent(app, shiftId, end) ?: return
            val alarm = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val exactOk = Build.VERSION.SDK_INT < 31 || try {
                alarm.canScheduleExactAlarms()
            } catch (_: Exception) {
                false
            }
            if (exactOk) {
                try {
                    alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, end, pending)
                } catch (_: Exception) {
                    alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, end, pending)
                }
            } else {
                alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, end, pending)
            }
            prefs(app).edit().putString(KEY_ALARM_SHIFT, shiftId).putLong(KEY_ALARM_END, end).apply()
        } catch (_: Exception) {
        }
    }

    /**
     * Si hay un turno abierto y no hay alarma programada para él
     * (por ejemplo, después de reiniciar el teléfono, o en un turno
     * que empezó antes de esta versión), la programa. No hace nada
     * si no hay turno abierto o si la alarma ya está puesta. Si la
     * hora de salida YA pasó y el turno sigue abierto (M32), no sale
     * en silencio: avisa de inmediato (o lo deja pendiente si falta
     * el permiso; con la pantalla de trabajo en primer plano el
     * diálogo ya cubre el caso, ver notifyCloseTime).
     */
    fun ensureShiftEndScheduled(c: Context) {
        try {
            val app = c.applicationContext
            val shift = Store.shift(app) ?: run {
                cancelShiftEnd(app)
                return
            }
            val shiftId = shift.optString("shiftId").orEmpty()
            val end = shiftEndMillis(shift)
            if (shiftId.isBlank() || end <= 0L) return
            if (end <= System.currentTimeMillis()) {
                if (shift.optLong("closingTs", 0L) == 0L && !shift.optBoolean("finishPending", false)) {
                    notifyCloseTime(app, shiftId)
                }
                return
            }
            val p = prefs(app)
            if (p.getString(KEY_ALARM_SHIFT, null) == shiftId &&
                p.getLong(KEY_ALARM_END, 0L) == end
            ) return
            scheduleShiftEnd(app, shift)
        } catch (_: Exception) {
        }
    }

    /** Cancela el aviso de cierre (al cerrar el turno o al iniciar otro). */
    fun cancelShiftEnd(c: Context) {
        try {
            val app = c.applicationContext
            val p = prefs(app)
            val shiftId = p.getString(KEY_ALARM_SHIFT, null).orEmpty()
            val end = p.getLong(KEY_ALARM_END, 0L)
            if (shiftId.isNotBlank() && end > 0L) {
                val pending = try {
                    PendingIntent.getBroadcast(
                        app, ALARM_REQUEST, alarmIntent(app, shiftId, end),
                        PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
                    )
                } catch (_: Exception) {
                    null
                }
                if (pending != null) {
                    (app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager)?.cancel(pending)
                    pending.cancel()
                }
            }
            p.edit().remove(KEY_ALARM_SHIFT).remove(KEY_ALARM_END).apply()
        } catch (_: Exception) {
        }
    }
}

/**
 * Recibe la alarma de cierre de turno. Solo avisa si de verdad hay
 * un turno abierto, es el mismo turno de la alarma y ya llegó (o pasó)
 * su hora de salida. Si la alarma sonó antes de tiempo (alarma no
 * exacta), vuelve a programarla para la hora correcta.
 */
class ShiftEndReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            val app = context.applicationContext
            val shiftId = intent.getStringExtra("shiftId").orEmpty()
            val endTs = intent.getLongExtra("endTs", 0L)
            if (shiftId.isBlank() || endTs <= 0L) return
            val shift = Store.shift(app) ?: return
            if (shift.optString("shiftId") != shiftId) return
            if (shift.optLong("closingTs", 0L) > 0L) return
            if (shift.optBoolean("finishPending", false)) return
            if (System.currentTimeMillis() < endTs) {
                SeneNotifications.scheduleShiftEnd(app, shift)
                return
            }
            SeneNotifications.notifyCloseTime(app, shiftId)
        } catch (_: Exception) {
        }
    }
}

/**
 * Receptor de arranque (M32): las alarmas se pierden al reiniciar el
 * teléfono, así que al arrancar se vuelve a programar el aviso de
 * cierre del turno abierto (o se avisa de inmediato si su hora ya
 * pasó). Solo reprograma: nunca inventa un turno ni cierra nada.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        try {
            SeneNotifications.ensureShiftEndScheduled(context.applicationContext)
        } catch (_: Exception) {
        }
    }
}
