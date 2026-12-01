package com.sene.ventas

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

/**
 * Reintento del envío [SYNC] en segundo plano (F-10).
 *
 * Cuando un envío "al instante" falla (sin internet o el servidor no
 * responde), SyncTransport guarda el MISMO paquete y programa este
 * trabajo: WorkManager lo corre cuando hay internet, con espera creciente
 * entre intentos, hasta que el paquete salga. El trabajo manda el mismo
 * texto guardado, no crea otro paquete; el servidor ignora los eventos
 * ya confirmados (INSERT OR IGNORE por event_id), así que reenviar no
 * duplica nada.
 *
 * Si los eventos del paquete ya no están pendientes (otro envío los
 * confirmó mientras tanto), no hay nada que mandar y el trabajo termina
 * bien. Si el envío se rechaza por licencia no vigente, negocio no
 * encontrado o paquete inválido, tampoco se reintenta: el paquete queda
 * pendiente y el próximo envío lo vuelve a intentar.
 * Sin internet el trabajo ni siquiera arranca (lo pide con la condición
 * de red); cuando vuelve internet, WorkManager lo corre solo.
 */
class SyncRetryWorker(appContext: Context, params: WorkerParameters) : Worker(appContext, params) {
    override fun doWork(): Result {
        val (pkg, installationId) = SyncTransport.retryPackage(applicationContext)
            ?: return Result.success()
        val pendingIds = SeneSync.pending(applicationContext)
            .map { SeneSyncCore.eventIdOf(it) }
        if (!SyncTransport.hasPendingEvents(SyncTransport.extractEventIds(pkg), pendingIds)) {
            SyncTransport.clearRetryPackage(applicationContext, pkg)
            return Result.success()
        }
        return when (SyncTransport.sendPackageOutcome(applicationContext, pkg, installationId)) {
            SyncTransport.SendOutcome.SENT, SyncTransport.SendOutcome.GIVE_UP -> {
                SyncTransport.clearRetryPackage(applicationContext, pkg)
                // Si mientras se mandaba llegó otro paquete fallido, que se reintente también.
                if (SyncTransport.retryPackage(applicationContext) != null) Result.retry()
                else Result.success()
            }
            SyncTransport.SendOutcome.RETRY -> Result.retry()
        }
    }
}
