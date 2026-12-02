package com.sene.ventas

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Nómina multiempleado y asistencia persistente, completamente local. */
object EmployeePayroll {
    private const val PREFS="sene_employee_payroll_v2"
    private const val CONFIGS="employee_configs"
    private const val ENTRIES="payroll_entries"
    private const val ATTENDANCE="attendance_days"

    data class Config(
        val employee:String,val dailyHours:Int,val weeklySalaryCents:Long,
        val workDays:Int,val restDay:Int,val payDay:Int,
        val workDaysOfWeek:Set<Int> = emptySet(),
        val employeeId:String = "",val createdAt:Long = System.currentTimeMillis()
    )
    data class Capacity(val adjustedSalaryCents:Long,val limitCents:Long,val committedCents:Long,val availableCents:Long,val earnedCents:Long=0L)
    data class Entry(
        val id:String,val employee:String,val type:String,val amountCents:Long,
        val reason:String,val description:String,val timestamp:Long,val periodKey:String,
        val settled:Boolean,val employeeId:String = ""
    )
    data class Attendance(val employeeId:String,val date:String,val startedAt:Long,val closedAt:Long,val closureReason:String="",val closureSource:String="",val completedWorkday:Boolean=false)

    /** Días de descanso: los días de la semana que NO son laborales, en orden domingo a sábado. */
    fun restDaysOfWeek(workDaysOfWeek:Set<Int>): List<Int> = (Calendar.SUNDAY..Calendar.SATURDAY).filter{it !in workDaysOfWeek}

    private fun prefs(c:Context)=c.applicationContext.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
    private fun activeId(c:Context):String=Store.shift(c)?.optString("employeeId").orEmpty()
    private fun dateKey(ts:Long):String=SimpleDateFormat("yyyy-MM-dd",Locale.US).format(Date(ts))
    private fun parseDate(s:String):Long=try{SimpleDateFormat("yyyy-MM-dd",Locale.US).parse(s)?.time?:0L}catch(_:Exception){0L}

    fun configs(c:Context):List<Config>{
        val raw=prefs(c).getString(CONFIGS,null)
        if(raw!=null)return try{val a=JSONArray(raw);buildList{for(i in 0 until a.length()){val x=a.optJSONObject(i)?:continue;decodeConfig(x)?.let{add(it)}}}}catch(_:Exception){emptyList()}
        // Migra una configuración antigua a un perfil existente, si lo encuentra.
        val legacy=c.getSharedPreferences("sene_employee_payroll_v1",Context.MODE_PRIVATE).getString("employee_config",null)?:return emptyList()
        return try{
            val x=JSONObject(legacy);val profile=WorkerProfiles.all(c).firstOrNull{it.name.equals(x.optString("employee"),true)}
            val rest=x.optInt("restDay",Calendar.SUNDAY);val count=x.optInt("workDays",6)
            val days=listOf(Calendar.MONDAY,Calendar.TUESDAY,Calendar.WEDNESDAY,Calendar.THURSDAY,Calendar.FRIDAY,Calendar.SATURDAY,Calendar.SUNDAY).filter{it!=rest}.take(count).toSet()
            val cfg=Config(x.optString("employee"),x.optInt("dailyHours",8),x.optLong("weeklySalaryCents"),days.size,rest,x.optInt("payDay",Calendar.SATURDAY),days,profile?.id.orEmpty(),System.currentTimeMillis())
            listOf(cfg)
        }catch(_:Exception){emptyList()}
    }
    private fun decodeConfig(x:JSONObject):Config?{
        val id=x.optString("employeeId");val name=x.optString("employee")
        val a=x.optJSONArray("workDaysOfWeek")?:JSONArray()
        val days=buildSet{for(i in 0 until a.length())a.optInt(i).takeIf{it in Calendar.SUNDAY..Calendar.SATURDAY}?.let{add(it)}}
        if(name.isBlank()||id.isBlank()||days.isEmpty())return null
        return Config(name,x.optInt("dailyHours",8).coerceIn(1,24),x.optLong("weeklySalaryCents").coerceAtLeast(0),days.size,
            restDaysOfWeek(days).firstOrNull()?:Calendar.SUNDAY,
            // 0 = sin fecha guardada. No se pone "ahora" por omisión: esa
            // hora de lectura se re-guardaba como fecha de creación falsa.
            x.optInt("payDay",Calendar.SATURDAY),days,id,x.optLong("createdAt",0L))
    }
    fun config(c:Context,employeeId:String?=null):Config?{
        val id=employeeId?.takeIf{it.isNotBlank()}?:activeId(c)
        val all=configs(c)
        return if(id.isNotBlank())all.firstOrNull{it.employeeId==id} else all.firstOrNull()
    }
    fun saveConfig(c:Context,cfg:Config):Boolean{
        val id=cfg.employeeId.ifBlank{WorkerProfiles.all(c).firstOrNull{it.name.equals(cfg.employee,true)}?.id.orEmpty()}
        val days=cfg.workDaysOfWeek
        if(id.isBlank()||cfg.employee.isBlank()||cfg.dailyHours !in 1..24||cfg.weeklySalaryCents<=0||days.isEmpty()||
            days.any{it !in Calendar.SUNDAY..Calendar.SATURDAY}||cfg.payDay !in Calendar.SUNDAY..Calendar.SATURDAY)return false
        val saved=cfg.copy(employeeId=id,workDays=days.size,restDay=restDaysOfWeek(days).firstOrNull()?:Calendar.SUNDAY)
        val raw=prefs(c).getString(CONFIGS,null)
        val existing=if(raw!=null) try{val a0=JSONArray(raw);buildList{for(i in 0 until a0.length())decodeConfig(a0.optJSONObject(i)?:continue)?.let{add(it)}}}catch(_:Exception){emptyList()} else {
            val legacy=c.getSharedPreferences("sene_employee_payroll_v1",Context.MODE_PRIVATE).getString("employee_config",null)
            try{
                if(legacy==null) emptyList() else {
                    val x=JSONObject(legacy);val oldProfile=WorkerProfiles.all(c).firstOrNull{it.name.equals(x.optString("employee"),true)}
                    if(oldProfile==null||oldProfile.id==id) emptyList() else {
                        val rest=x.optInt("restDay",Calendar.SUNDAY);val count=x.optInt("workDays",6)
                        val oldDays=listOf(Calendar.MONDAY,Calendar.TUESDAY,Calendar.WEDNESDAY,Calendar.THURSDAY,Calendar.FRIDAY,Calendar.SATURDAY,Calendar.SUNDAY).filter{it!=rest}.take(count).toSet()
                        listOf(Config(oldProfile.name,x.optInt("dailyHours",8),x.optLong("weeklySalaryCents"),oldDays.size,rest,x.optInt("payDay",Calendar.SATURDAY),oldDays,oldProfile.id,System.currentTimeMillis()))
                    }
                }
            }catch(_:Exception){emptyList()}
        }
        val all=existing.filterNot{it.employeeId==id}+saved
        val a=JSONArray()
        all.forEach{x->a.put(JSONObject().put("employeeId",x.employeeId).put("employee",x.employee).put("dailyHours",x.dailyHours)
            .put("weeklySalaryCents",x.weeklySalaryCents).put("workDays",x.workDays).put("restDay",x.restDay)
            .put("payDay",x.payDay).put("createdAt",x.createdAt)
            .put("workDaysOfWeek",JSONArray().apply{x.workDaysOfWeek.sorted().forEach{put(it)}}))}
        return prefs(c).edit().putString(CONFIGS,a.toString()).commit()
    }
    fun periodKey(timestamp:Long,payDay:Int):String{
        val cal=Calendar.getInstance().apply{timeInMillis=timestamp}
        val delta=(cal.get(Calendar.DAY_OF_WEEK)-payDay+7)%7
        cal.add(Calendar.DAY_OF_YEAR,-delta)
        return dateKey(cal.timeInMillis)
    }
    private fun periodStart(ts:Long,payDay:Int):Calendar=Calendar.getInstance().apply{timeInMillis=parseDate(periodKey(ts,payDay))}
    fun attendance(c:Context):List<Attendance>{
        val raw=prefs(c).getString(ATTENDANCE,"[]")?: "[]"
        return try{val a=JSONArray(raw);buildList{for(i in 0 until a.length()){val x=a.optJSONObject(i)?:continue;add(Attendance(x.optString("employeeId"),x.optString("date"),x.optLong("startedAt"),x.optLong("closedAt"),x.optString("closureReason"),x.optString("closureSource"),x.optBoolean("completedWorkday",false)))}}}catch(_:Exception){emptyList()}
    }
    private fun saveAttendance(c:Context,items:List<Attendance>):Boolean{
        val a=JSONArray();items.forEach{x->a.put(JSONObject().put("employeeId",x.employeeId).put("date",x.date).put("startedAt",x.startedAt).put("closedAt",x.closedAt).put("closureReason",x.closureReason).put("closureSource",x.closureSource).put("completedWorkday",x.completedWorkday))}
        return prefs(c).edit().putString(ATTENDANCE,a.toString()).commit()
    }
    @Synchronized fun recordShiftStart(c:Context,employeeId:String,ts:Long=System.currentTimeMillis()):Boolean{
        if(employeeId.isBlank())return false
        val key=dateKey(ts);val all=attendance(c).toMutableList()
        // Si ya hay un turno abierto ese día, no se crea otro ni se manda
        // otro marcaje de entrada: es el mismo turno (por ejemplo, si se
        // tocó dos veces INICIAR TURNO). El segundo turno del día solo se
        // guarda cuando el anterior ya se cerró.
        if(all.any{it.employeeId==employeeId&&it.date==key&&it.startedAt>0L&&it.closedAt==0L})return true
        all.add(Attendance(employeeId,key,ts,0L))
        val ok=saveAttendance(c,all)
        if(ok)SeneSync.emitAttendanceIn(c,employeeId,Store.shift(c)?.optString("shiftId").orEmpty(),ts)
        return ok
    }
    @Synchronized fun recordShiftEnd(c:Context,employeeId:String,ts:Long=System.currentTimeMillis(),reason:String="",source:String="",completedWorkday:Boolean=false):Boolean{
        if(employeeId.isBlank())return false
        val key=dateKey(ts);val all=attendance(c).toMutableList()
        // Se cierra el turno abierto de ese día; si hay varios renglones,
        // el abierto es el último. Sin turno abierto, se cierra el primero
        // que haya ese día (o se agrega el registro si no hay ninguno).
        val i=all.indexOfLast{it.employeeId==employeeId&&it.date==key&&it.startedAt>0L&&it.closedAt==0L}.takeIf{it>=0}?:all.indexOfFirst{it.employeeId==employeeId&&it.date==key}
        // Si el turno de ese día ya está cerrado, no se vuelve a cerrar ni
        // se emite otra salida: es el mismo cierre (por ejemplo, si se
        // reintentó guardar el reporte después de un error).
        if(i>=0&&all[i].closedAt>0L)return true
        if(i>=0)all[i]=all[i].copy(closedAt=ts,closureReason=reason,closureSource=source,completedWorkday=completedWorkday) else all.add(Attendance(employeeId,key,0L,ts,reason,source,completedWorkday))
        val ok=saveAttendance(c,all)
        if(ok)SeneSync.emitAttendanceOut(c,employeeId,Store.shift(c)?.optString("shiftId").orEmpty(),ts,reason)
        return ok
    }
    /**
     * Fecha de creación que manda para las faltas. Gana la fecha guardada
     * en el perfil del trabajador; si el perfil no la tiene (creado antes
     * de este cambio), la evidencia más antigua que exista de él: su
     * primer registro de asistencia o la fecha de su configuración, la
     * más antigua de las dos. Sin ninguna de ellas no hay fecha: no se
     * inventa ninguna (devuelve null).
     */
    fun resolveCreatedAt(configCreatedAt:Long,profileCreatedAt:Long,oldestEvidenceMillis:Long?):Long?{
        if(profileCreatedAt>0L)return profileCreatedAt
        val known=listOf(configCreatedAt,oldestEvidenceMillis?:0L).filter{it>0L}
        return known.minOrNull()
    }
    /** Fecha de creación efectiva de un trabajador, o null si no se sabe. */
    fun effectiveCreatedAt(c:Context,cfg:Config):Long?{
        val profile=WorkerProfiles.all(c).firstOrNull{it.id==cfg.employeeId}
        val oldestAttendance=attendance(c).filter{it.employeeId==cfg.employeeId}
            .flatMap{listOf(it.startedAt,it.closedAt)}.filter{it>0L}.minOrNull()
        return resolveCreatedAt(cfg.createdAt,profile?.createdAt?:0L,oldestAttendance)
    }
    /**
     * Cuenta de faltas en días puros, sin teléfono: días laborales del
     * periodo, desde el día DESPUÉS de la creación del perfil hasta
     * ayer, sin registro de entrada. El día de la creación nunca es
     * falta (el trabajador se registró ese día, quizá después de su
     * horario) y los días anteriores a la creación tampoco. Sin fecha
     * de creación conocida no se cuenta ninguna falta: esos días son
     * "sin registro", no faltas.
     */
    fun countAbsences(periodStartMillis:Long,createdAtMillis:Long,todayMillis:Long,workDaysOfWeek:Set<Int>,attendedDates:Set<String>):Int{
        if(createdAtMillis<=0L)return 0
        val first=Calendar.getInstance().apply{timeInMillis=createdAtMillis;set(Calendar.HOUR_OF_DAY,0);set(Calendar.MINUTE,0);set(Calendar.SECOND,0);set(Calendar.MILLISECOND,0);add(Calendar.DAY_OF_YEAR,1)}
        val begin=maxOf(periodStartMillis,first.timeInMillis)
        val cal=Calendar.getInstance().apply{timeInMillis=begin;set(Calendar.HOUR_OF_DAY,0);set(Calendar.MINUTE,0);set(Calendar.SECOND,0);set(Calendar.MILLISECOND,0)}
        val today=dateKey(todayMillis);var count=0;var guard=0
        while(dateKey(cal.timeInMillis)<today&&guard++<8){
            if(cal.get(Calendar.DAY_OF_WEEK) in workDaysOfWeek&&dateKey(cal.timeInMillis) !in attendedDates)count++
            cal.add(Calendar.DAY_OF_YEAR,1)
        }
        return count
    }
    fun absences(c:Context,employeeId:String,ts:Long=System.currentTimeMillis()):Int{
        val cfg=config(c,employeeId)?:return 0
        // Sin fecha de creación conocida no se cuenta ninguna falta.
        val created=effectiveCreatedAt(c,cfg)?:return 0
        val start=periodStart(ts,cfg.payDay)
        val attended=attendance(c).filter{it.employeeId==employeeId&&it.startedAt>0}.map{it.date}.toSet()
        return countAbsences(start.timeInMillis,created,ts,cfg.workDaysOfWeek,attended)
    }
    fun earlyExitMinutes(c:Context,employeeId:String,ts:Long=System.currentTimeMillis()):Long{
        val cfg=config(c,employeeId)?:return 0L
        val first=periodKey(ts,cfg.payDay);val last=dateKey(ts)
        val required=cfg.dailyHours*3600000L
        return attendance(c).filter{it.employeeId==employeeId&&it.date>=first&&it.date<=last&&it.startedAt>0L&&it.closedAt>0L}
            .sumOf{record->((required-(record.closedAt-record.startedAt)).coerceAtLeast(0L)+59999L)/60000L}
    }
    fun earlyExitDeductionCents(c:Context,employeeId:String,ts:Long=System.currentTimeMillis()):Long{
        val cfg=config(c,employeeId)?:return 0L
        val minutes=earlyExitMinutes(c,employeeId,ts)
        // F-13: cuenta exacta en enteros y redondeo al centavo más cercano:
        // la tarifa por hora en Double podía cruzar el medio centavo por
        // abajo y descontar un centavo de menos.
        val denom=cfg.workDays.toLong()*cfg.dailyHours.toLong()*60L
        return ((cfg.weeklySalaryCents*minutes+denom/2)/denom).coerceAtLeast(0L)
    }
    fun entries(c:Context,employeeId:String?=null):List<Entry>{
        val raw=prefs(c).getString(ENTRIES,"[]")?: "[]"
        return try{val a=JSONArray(raw);buildList{for(i in 0 until a.length()){val x=a.optJSONObject(i)?:continue
            val e=Entry(x.optString("id"),x.optString("employee"),x.optString("type"),x.optLong("amountCents").coerceAtLeast(0),
                x.optString("reason"),x.optString("description"),x.optLong("timestamp"),x.optString("periodKey"),x.optBoolean("settled"),x.optString("employeeId"))
            if(employeeId.isNullOrBlank()||e.employeeId==employeeId)add(e)
        }}}catch(_:Exception){emptyList()}
    }
    private fun saveEntries(c:Context,items:List<Entry>):Boolean{
        val a=JSONArray();items.forEach{e->a.put(JSONObject().put("id",e.id).put("employeeId",e.employeeId).put("employee",e.employee).put("type",e.type)
            .put("amountCents",e.amountCents).put("reason",e.reason).put("description",e.description).put("timestamp",e.timestamp)
            .put("periodKey",e.periodKey).put("settled",e.settled))}
        return prefs(c).edit().putString(ENTRIES,a.toString()).commit()
    }
    /**
     * Tope de préstamos y consumos según tiempo trabajado (dueño 2026-12-01):
     * lo devengado hasta ahora es el sueldo por el tiempo realmente
     * trabajado en el periodo, no el sueldo semanal completo. Cada día
     * con registro vale según los minutos trabajados (un día completo =
     * sueldo semanal / días laborables; un día corto vale menos; el día
     * en curso vale los minutos que lleva hasta ahora). Las faltas no
     * generan nada y las salidas anticipadas ya vienen descontadas
     * porque el día corto vale menos. Por eso el tope ya trae
     * descontadas las faltas y los cierres anticipados antes del
     * préstamo o consumo: se descuentan del mismo 50%, no después.
     * Sin horas extra con pago aparte en el código: las horas de más
     * de un día solo cuentan hasta el valor de ese día, y el total
     * nunca pasa del sueldo semanal. Un turno que quedó abierto
     * (sin cierre) cuenta hasta el valor de un día, nunca más. Un
     * registro solo con cierre y sin entrada no aporta nada, porque
     * no se sabe cuánto se trabajó.
     * Lógica pura, sin teléfono: se prueba sin Context.
     */
    fun earnedSoFarCents(weeklySalaryCents:Long,workDays:Int,dailyHours:Int,employeeId:String,attendance:List<Attendance>,periodStartMillis:Long,nowMillis:Long):Long{
        if(weeklySalaryCents<=0L||workDays<=0||dailyHours<=0||employeeId.isBlank())return 0L
        val first=dateKey(periodStartMillis);val today=dateKey(nowMillis)
        val dayMillis=dailyHours*3600000L;val weekMillis=workDays.toLong()*dayMillis
        val byDate=attendance.filter{it.employeeId==employeeId&&it.startedAt>0L&&it.date>=first&&it.date<=today}
            .groupBy{it.date}
        var total=0L
        for((_,records) in byDate){
            var millis=0L
            for(r in records){
                // El cierre nunca acredita más allá de ahora: una hora
                // de cierre futura (reloj mal puesto) no genera nada.
                val end=if(r.closedAt>0L)minOf(r.closedAt,nowMillis) else nowMillis
                if(end>r.startedAt)millis+=(end-r.startedAt)
            }
            millis=millis.coerceAtMost(dayMillis)
            total+=((weeklySalaryCents*millis+weekMillis/2)/weekMillis)
        }
        return total.coerceAtMost(weeklySalaryCents)
    }
    /** Lo devengado hasta ahora por un trabajador en el periodo en curso. */
    fun earnedSoFar(c:Context,employeeId:String,ts:Long=System.currentTimeMillis()):Long{
        val cfg=config(c,employeeId)?:return 0L
        return earnedSoFarCents(cfg.weeklySalaryCents,cfg.workDays,cfg.dailyHours,employeeId,attendance(c),periodStart(ts,cfg.payDay).timeInMillis,ts)
    }
    /** Disponible para préstamos y consumos: 50% de lo devengado menos lo ya tomado en el periodo. */
    fun availableCents(earnedCents:Long,committedCents:Long):Long=(earnedCents/2-committedCents).coerceAtLeast(0L)
    fun capacity(c:Context,employeeId:String,ts:Long=System.currentTimeMillis()):Capacity{
        val cfg=config(c,employeeId)?:return Capacity(0,0,0,0)
        val absent=absences(c,employeeId,ts)
        // F-13: el descuento por falta redondea al centavo más cercano sobre
        // el total (sueldo*faltas/días); la tarifa diaria recortada perdía
        // centavos en cada falta.
        val deduction=((cfg.weeklySalaryCents*absent+cfg.workDays/2)/cfg.workDays).coerceAtMost(cfg.weeklySalaryCents);val early=earlyExitDeductionCents(c,employeeId,ts).coerceAtMost((cfg.weeklySalaryCents-deduction).coerceAtLeast(0));val adjusted=(cfg.weeklySalaryCents-deduction-early).coerceAtLeast(0)
        // Tope por tiempo trabajado: el límite es el 50% de lo devengado
        // hasta ahora, no del sueldo semanal completo. Si aún no ha
        // generado nada, el límite es 0 y no se puede pedir nada.
        // NOTA: un préstamo aprobado aquí ya no puede quedar recortado
        // después en nómina por faltas que vengan luego, porque lo
        // devengado solo crece con los días trabajados y el neto del
        // periodo es lo devengado final menos lo tomado; solo el redondeo
        // a centavos puede moverlo unos centavos. El orden de descuentos
        // de la nómina (faltas, cierre anticipado, préstamo, consumo)
        // no se cambia: las faltas y cierres ya están dentro de lo
        // devengado antes de calcular este tope.
        val earned=earnedSoFarCents(cfg.weeklySalaryCents,cfg.workDays,cfg.dailyHours,employeeId,attendance(c),periodStart(ts,cfg.payDay).timeInMillis,ts)
        val limit=earned/2;val key=periodKey(ts,cfg.payDay)
        val committed=entries(c,employeeId).filter{it.periodKey==key&&!it.settled&&(it.type==TYPE_LOAN||it.type==TYPE_CONSUMPTION)}.sumOf{it.amountCents}
        return Capacity(adjusted,limit,committed,availableCents(earned,committed),earned)
    }
    fun capacity(c:Context,absences:Int, timestamp:Long=System.currentTimeMillis()):Capacity{
        val id=activeId(c);if(id.isNotBlank())return capacity(c,id,timestamp)
        val cfg=config(c)?:return Capacity(0,0,0,0)
        return capacity(c,cfg.employeeId,timestamp)
    }
    @Synchronized fun addRequest(c:Context,type:String,amountCents:Long,reason:String="",description:String="",absences:Int=0,
        timestamp:Long=System.currentTimeMillis(),employeeId:String=activeId(c),productCode:String="",productQty:Int=0):Entry?{
        if(type!=TYPE_LOAN&&type!=TYPE_CONSUMPTION||amountCents<=0||employeeId.isBlank())return null
        val cfg=config(c,employeeId)?:return null;val cap=capacity(c,employeeId,timestamp)
        // Tope por tiempo trabajado: si aún no ha generado nada, el
        // disponible es 0 y la solicitud se rechaza aquí, sin emitir el
        // evento PR/CO y sin enviar nada. El mensaje simple al trabajador
        // lo pone la pantalla que llamó (PayrollActivities).
        if(amountCents>cap.availableCents)return null
        val entry=Entry(UUID.randomUUID().toString(),cfg.employee,type,amountCents,reason.trim(),description.trim(),timestamp,periodKey(timestamp,cfg.payDay),false,employeeId)
        if(!saveEntries(c,entries(c)+entry))return null
        // Evento compacto [EC] para SeneAdmin (protocolo SYNC v1).
        if(type==TYPE_LOAN)SeneSync.emitLoan(c,entry.id,employeeId,amountCents,reason)
        else SeneSync.emitConsumption(c,entry.id,employeeId,productCode,productQty,amountCents)
        // Envío inmediato (regla del dueño 2026-11-30): los préstamos y
        // consumos se mandan luego luego, igual que al abrir/cerrar el turno.
        // Best-effort en segundo plano; si no hay nada pendiente no se manda
        // nada y un fallo jamás impide guardar la solicitud.
        try{val sendId=ActivationApi.installationId(c);val sendPackage=SeneSync.buildAndSavePackage(c,sendId);if(sendPackage!=null)SyncTransport.sendPackageBestEffort(c,sendPackage,sendId)}catch(_:Exception){}
        return entry
    }
    fun markSettled(c:Context,period:String,employeeId:String):Boolean{
        val updated=entries(c).map{if(it.employeeId==employeeId&&it.periodKey==period&&!it.settled)it.copy(settled=true)else it}
        return saveEntries(c,updated)
    }
    fun entriesForCurrentPeriod(c:Context,employeeId:String=activeId(c),ts:Long=System.currentTimeMillis()):List<Entry>{
        val cfg=config(c,employeeId)?:return emptyList();val key=periodKey(ts,cfg.payDay)
        return entries(c,employeeId).filter{it.periodKey==key&&!it.settled}
    }
    // F-34 (resto): el texto se forma desde centavos enteros, sin Double.
    // El recorte a 0 se conserva: todos los llamados pasan montos de nómina
    // que por construcción son >= 0 (sueldo, descuentos con tope, neto).
    fun money(cents:Long):String{val c=cents.coerceAtLeast(0);return "$"+(c/100)+"."+String.format(Locale.US,"%02d",c%100)}
    const val TYPE_LOAN="LOAN"
    const val TYPE_CONSUMPTION="CONSUMPTION"
}
