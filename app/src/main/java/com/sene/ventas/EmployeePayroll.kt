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
        val settled:Boolean,val employeeId:String = "",
        // Estado de autorización (dueño 2026-12-02): vale para TYPE_LOAN
        // y, desde la decisión del dueño 2026-12-02 11:09 CST, también
        // para TYPE_CONSUMPTION. Una solicitud nueva nace PENDIENTE y
        // solo se descuenta cuando SeneAdmin la autoriza (APROBADO). Un
        // RECHAZADO nunca se descuenta ni ocupa lugar en el límite.
        // cashDelivered solo vale para préstamos (el consumo no mueve
        // efectivo); en un consumo siempre es true y no se usa.
        val status:String = STATUS_APPROVED,
        // Motivo que escribió el patrón al rechazar (o al autorizar),
        // si lo escribió. Se muestra en MIS SOLICITUDES.
        val statusNote:String = "",
        // ¿Ya se entregó el dinero en efectivo? Corrección del dueño
        // 2026-12-02 00:48 CST: el efectivo NO sale de caja al pedir
        // el préstamo; sale solo cuando SeneAdmin lo autoriza. Un
        // préstamo nuevo nace sin entregar (false) y se marca true al
        // autorizar, cuando se anota el movimiento de caja. Un
        // préstamo viejo sin estado ni marcador (de antes de este
        // cambio) se lee SIN entregar y PENDIENTE: sin evidencia de
        // que el dinero salió, no se da por entregado ni por
        // autorizado (ver entries). Un APROBADO con false ya NO es
        // un flujo: es solo el resto de que el teléfono se apague
        // justo entre guardar APROBADO y anotar el movimiento de
        // caja, o de que ese movimiento no se pueda anotar por error
        // (decisión del dueño 2026-12-02 00:56 CST: si la caja no
        // alcanza al autorizar, el préstamo sigue en espera y la
        // decisión vuelve sola; ver NOTAS §5).
        val cashDelivered:Boolean = true,
        // Producto del consumo (decisión del dueño 2026-12-02 11:22
        // CST: si se rechaza un consumo, el producto vuelve al
        // inventario): el código y la cantidad que salieron del
        // inventario al pedirlo. Solo vale para TYPE_CONSUMPTION; en
        // un préstamo siempre van vacíos. Un consumo guardado antes
        // de este cambio no trae estos datos: se leen vacíos y no se
        // puede devolver nada (ver consumptionReturn).
        val productCode:String = "",
        val productQty:Int = 0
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
    fun attendance(c:Context):List<Attendance>{
        val raw=prefs(c).getString(ATTENDANCE,"[]")?: "[]"
        return try{val a=JSONArray(raw);buildList{for(i in 0 until a.length()){val x=a.optJSONObject(i)?:continue;add(Attendance(x.optString("employeeId"),x.optString("date"),x.optLong("startedAt"),x.optLong("closedAt"),x.optString("closureReason"),x.optString("closureSource"),x.optBoolean("completedWorkday",false)))}}}catch(_:Exception){emptyList()}
    }
    private fun saveAttendance(c:Context,items:List<Attendance>):Boolean{
        val a=JSONArray();items.forEach{x->a.put(JSONObject().put("employeeId",x.employeeId).put("date",x.date).put("startedAt",x.startedAt).put("closedAt",x.closedAt).put("closureReason",x.closureReason).put("closureSource",x.closureSource).put("completedWorkday",x.completedWorkday))}
        return prefs(c).edit().putString(ATTENDANCE,a.toString()).commit()
    }
    /** Registra el inicio del turno y manda el marcaje de entrada (AE).
     * Devuelve los minutos de retardo (>=0) o -1 si no se pudo guardar.
     * El retardo se calcula con el horario fijo del trabajador (si lo
     * tiene): lo que la hora real pasa de la hora de entrada más la
     * tolerancia. Sin horario no hay retardo: 0. El retardo viaja en el
     * AE (campo TAR) para que SeneAdmin lo muestre en el aviso de
     * inicio de turno. */
    @Synchronized fun recordShiftStart(c:Context,employeeId:String,ts:Long=System.currentTimeMillis()):Int{
        if(employeeId.isBlank())return -1
        val late=WorkerScheduleStore.get(c,employeeId)?.let{WorkerScheduleStore.lateMinutes(it,ts)}?:0
        val key=dateKey(ts);val all=attendance(c).toMutableList()
        // Si ya hay un turno abierto ese día, no se crea otro ni se manda
        // otro marcaje de entrada: es el mismo turno (por ejemplo, si se
        // tocó dos veces INICIAR TURNO). El segundo turno del día solo se
        // guarda cuando el anterior ya se cerró.
        if(all.any{it.employeeId==employeeId&&it.date==key&&it.startedAt>0L&&it.closedAt==0L})return late
        all.add(Attendance(employeeId,key,ts,0L))
        val ok=saveAttendance(c,all)
        if(ok)SeneSync.emitAttendanceIn(c,employeeId,Store.shift(c)?.optString("shiftId").orEmpty(),ts,late)
        return if(ok)late else -1
    }
    @Synchronized fun recordShiftEnd(c:Context,employeeId:String,ts:Long=System.currentTimeMillis(),reason:String="",source:String="",completedWorkday:Boolean=false):Boolean{
        if(employeeId.isBlank())return false
        val key=dateKey(ts);val all=attendance(c).toMutableList()
        // Se cierran los turnos abiertos, sin importar la fecha: un turno
        // que cruza la medianoche empezó ayer y se cierra hoy (igual que
        // SeneAdmin). Solo si no hay ningún turno abierto se cierra el
        // primero que haya ese día (o se agrega el registro si no hay
        // ninguno).
        // L10 (auditoria 2026-12-07): se cierran TODOS los turnos abiertos
        // del trabajador, no solo el mas reciente: si llegara a haber dos
        // abiertos, el mas viejo ya no quedaria abierto para siempre.
        val open=all.indices.filter{all[it].employeeId==employeeId&&all[it].startedAt>0L&&all[it].closedAt==0L}
        if(open.isNotEmpty()){
            for(i in open)all[i]=all[i].copy(closedAt=ts,closureReason=reason,closureSource=source,completedWorkday=completedWorkday)
        } else {
            val i=all.indexOfFirst{it.employeeId==employeeId&&it.date==key}
            // Si el turno de ese día ya está cerrado, no se vuelve a cerrar ni
            // se emite otra salida: es el mismo cierre (por ejemplo, si se
            // reintentó guardar el reporte después de un error).
            if(i>=0&&all[i].closedAt>0L)return true
            if(i>=0)all[i]=all[i].copy(closedAt=ts,closureReason=reason,closureSource=source,completedWorkday=completedWorkday) else all.add(Attendance(employeeId,key,0L,ts,reason,source,completedWorkday))
        }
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
     * Primer día que puede ser falta (decisión del dueño 2026-12-02):
     * lo más tarde entre la fecha de creación del perfil y su primer
     * inicio de turno. La creación es la referencia del primer turno:
     * si el primer turno es después de la creación, los días entre la
     * creación y ese primer turno son "no tenía registro", no faltas;
     * si el primer turno es antes de la creación (o no hay registro
     * de turno), manda la creación. Sin ninguna de las dos fechas no
     * se inventa ninguna (0): esos días son "sin registro", no faltas.
     * Es la misma regla que SeneAdmin (faltaStartDate).
     */
    fun absenceStartMillis(createdAtMillis:Long,firstShiftMillis:Long):Long{
        val created=if(createdAtMillis>0L)dayStartMillis(createdAtMillis) else 0L
        val first=if(firstShiftMillis>0L)dayStartMillis(firstShiftMillis) else 0L
        return maxOf(created,first)
    }
    private fun dayStartMillis(ts:Long):Long=Calendar.getInstance().apply{timeInMillis=ts;set(Calendar.HOUR_OF_DAY,0);set(Calendar.MINUTE,0);set(Calendar.SECOND,0);set(Calendar.MILLISECOND,0)}.timeInMillis
    /**
     * Cuenta de faltas en días puros, sin teléfono: días laborales del
     * periodo, desde el primer día que puede ser falta (ver
     * [absenceStartMillis]: lo más tarde entre la creación del perfil
     * y su primer inicio de turno) hasta ayer, sin registro de entrada.
     * El día de la creación SÍ puede ser falta si no tiene registro
     * (decisión del dueño 2026-12-02; antes se empezaba al día
     * siguiente) y los días anteriores al primer inicio de turno son
     * "no tenía registro", no faltas. Sin ninguna fecha conocida (ni
     * creación ni primer turno) no se cuenta ninguna falta: esos días
     * son "sin registro", no faltas. Hoy no se cuenta: el día no ha
     * terminado. Excepción (G8, auditoría 2026-12-07): al calcular el
     * neto de una semana ya cerrada, el día de pago SÍ se cuenta como
     * posible falta (el día ya terminó), igual que SeneAdmin; se pide
     * con [includeToday].
     * Los días con vacaciones o permiso APROBADO (timeOffDates,
     * yyyy-MM-dd) tampoco son falta (decisión del dueño 2026-12-01):
     * esos días no cuentan en la nómina.
     */
    fun countAbsences(periodStartMillis:Long,createdAtMillis:Long,todayMillis:Long,workDaysOfWeek:Set<Int>,attendedDates:Set<String>,timeOffDates:Set<String> = emptySet(),firstShiftMillis:Long=0L,includeToday:Boolean=false):Int{
        val start=absenceStartMillis(createdAtMillis,firstShiftMillis)
        if(start<=0L)return 0
        val begin=maxOf(periodStartMillis,start)
        val cal=Calendar.getInstance().apply{timeInMillis=begin;set(Calendar.HOUR_OF_DAY,0);set(Calendar.MINUTE,0);set(Calendar.SECOND,0);set(Calendar.MILLISECOND,0)}
        val today=dateKey(todayMillis);var count=0;var guard=0
        while(guard++<8&&(if(includeToday)dateKey(cal.timeInMillis)<=today else dateKey(cal.timeInMillis)<today)){
            if(cal.get(Calendar.DAY_OF_WEEK) in workDaysOfWeek&&dateKey(cal.timeInMillis) !in attendedDates&&dateKey(cal.timeInMillis) !in timeOffDates)count++
            cal.add(Calendar.DAY_OF_YEAR,1)
        }
        return count
    }
    fun absences(c:Context,employeeId:String,ts:Long=System.currentTimeMillis()):Int{
        val cfg=config(c,employeeId)?:return 0
        // Sin fecha de creación conocida no se cuenta ninguna falta.
        val created=effectiveCreatedAt(c,cfg)?:return 0
        // La semana es la que termina el próximo día de pago (igual que
        // en el neto): el viernes de pago ya no se reinicia el conteo.
        val start=payrollWeekStartMillis(ts,cfg.payDay)
        val all=attendance(c).filter{it.employeeId==employeeId}
        val attended=all.filter{it.startedAt>0}.map{it.date}.toSet()
        val firstShift=all.filter{it.startedAt>0L}.minOfOrNull{it.startedAt}?:0L
        return countAbsences(start,created,ts,cfg.workDaysOfWeek,attended,WorkerTimeOff.diasCubiertos(c,employeeId),firstShift)
    }
    /**
     * Día de pago que cierra la semana en curso (igual que SeneAdmin:
     * la semana es la que termina el próximo día de pago; si hoy es
     * día de pago, la semana termina hoy). La semana empieza 6 días
     * antes de ese día: de sábado a viernes cuando se paga el viernes.
     */
    fun payrollWeekEndMillis(ts:Long,payDay:Int):Long{
        val cal=Calendar.getInstance().apply{timeInMillis=ts;set(Calendar.HOUR_OF_DAY,0);set(Calendar.MINUTE,0);set(Calendar.SECOND,0);set(Calendar.MILLISECOND,0)}
        val delta=(payDay-cal.get(Calendar.DAY_OF_WEEK)+7)%7
        cal.add(Calendar.DAY_OF_YEAR,delta)
        return cal.timeInMillis
    }
    fun payrollWeekStartMillis(ts:Long,payDay:Int):Long{
        val cal=Calendar.getInstance().apply{timeInMillis=payrollWeekEndMillis(ts,payDay);add(Calendar.DAY_OF_YEAR,-6)}
        return cal.timeInMillis
    }
    /** Fecha (yyyy-MM-dd) del día de pago que cierra la semana en curso. */
    fun payrollWeekEndKey(ts:Long,payDay:Int):String=dateKey(payrollWeekEndMillis(ts,payDay))

    /** Tarifa de un día, redondeada al centavo más cercano: sueldo / días. */
    fun dailyCents(weeklySalaryCents:Long,workDays:Int):Long{
        if(weeklySalaryCents<=0L||workDays<=0)return 0L
        return (weeklySalaryCents+workDays/2)/workDays
    }
    /**
     * Descuento por faltas, redondeado POR DÍA (no sobre el total):
     * cada falta vale la tarifa diaria redondeada. $2,500 / 6 días =
     * $416.67 por falta; 2 faltas = $833.34 (SeneAdmin redondea una
     * sola vez sobre el total y da $833.33, un centavo menos).
     */
    fun absenceDeductionCents(weeklySalaryCents:Long,workDays:Int,absenceCount:Int):Long{
        if(absenceCount<=0)return 0L
        return (dailyCents(weeklySalaryCents,workDays)*absenceCount).coerceAtMost(weeklySalaryCents.coerceAtLeast(0L))
    }

    /**
     * Cierre anticipado POR DÍA (regla canónica, igual en SeneAdmin):
     * se suman todos los turnos del día; solo los días con todos los
     * turnos cerrados pueden generar descuento; un día con un turno
     * todavía abierto NO genera ese descuento (sus minutos ya cuentan
     * como parcial del día en lo devengado). Un turno partido 4 h + 4 h
     * el mismo día suma 8 h y da $0 de descuento. Lo que falta de menos
     * de 1 minuto se ignora (se trunca, no se redondea hacia arriba).
     * El descuento de cada día se redondea por día, no sobre el total.
     * Lógica pura, sin teléfono: se prueba sin Context.
     */
    data class EarlyExitDay(val date:String,val missingMinutes:Long,val deductionCents:Long)
    fun earlyExitByDay(weeklySalaryCents:Long,workDays:Int,dailyHours:Int,employeeId:String,attendance:List<Attendance>,firstDate:String,lastDate:String,nowMillis:Long):List<EarlyExitDay>{
        if(weeklySalaryCents<=0L||workDays<=0||dailyHours<=0||employeeId.isBlank())return emptyList()
        val required=dailyHours*3600000L
        val denom=workDays.toLong()*dailyHours.toLong()*60L
        val byDate=attendance.filter{it.employeeId==employeeId&&it.startedAt>0L&&it.date>=firstDate&&it.date<=lastDate}.groupBy{it.date}
        return byDate.mapNotNull{(date,records)->
            // Un turno abierto ese día cancela el descuento del día.
            if(records.any{it.closedAt<=0L})return@mapNotNull null
            var worked=0L
            for(r in records){val end=minOf(r.closedAt,nowMillis);if(end>r.startedAt)worked+=(end-r.startedAt)}
            val missing=required-worked
            if(missing<60000L)return@mapNotNull null
            val minutes=missing/60000L
            val deduction=((weeklySalaryCents*minutes+denom/2)/denom).coerceAtLeast(0L)
            EarlyExitDay(date,minutes,deduction)
        }.sortedBy{it.date}
    }
    /** Minutos que faltaron por cierres anticipados, por día. */
    fun earlyExitMinutes(weeklySalaryCents:Long,workDays:Int,dailyHours:Int,employeeId:String,attendance:List<Attendance>,firstDate:String,lastDate:String,nowMillis:Long):Long=
        earlyExitByDay(weeklySalaryCents,workDays,dailyHours,employeeId,attendance,firstDate,lastDate,nowMillis).sumOf{it.missingMinutes}
    /** Descuento por cierres anticipados, redondeado por día. */
    fun earlyExitDeductionCents(weeklySalaryCents:Long,workDays:Int,dailyHours:Int,employeeId:String,attendance:List<Attendance>,firstDate:String,lastDate:String,nowMillis:Long):Long=
        earlyExitByDay(weeklySalaryCents,workDays,dailyHours,employeeId,attendance,firstDate,lastDate,nowMillis).sumOf{it.deductionCents}
    /** Minutos que faltaron por cierres anticipados en la semana en curso. */
    fun earlyExitMinutes(c:Context,employeeId:String,ts:Long=System.currentTimeMillis()):Long{
        val cfg=config(c,employeeId)?:return 0L
        val weekEnd=payrollWeekEndMillis(ts,cfg.payDay);val weekStart=payrollWeekStartMillis(ts,cfg.payDay)
        return earlyExitMinutes(cfg.weeklySalaryCents,cfg.workDays,cfg.dailyHours,employeeId,attendance(c),dateKey(weekStart),dateKey(weekEnd),ts)
    }
    /** Descuento por cierres anticipados en la semana en curso. */
    fun earlyExitDeductionCents(c:Context,employeeId:String,ts:Long=System.currentTimeMillis()):Long{
        val cfg=config(c,employeeId)?:return 0L
        val weekEnd=payrollWeekEndMillis(ts,cfg.payDay);val weekStart=payrollWeekStartMillis(ts,cfg.payDay)
        return earlyExitDeductionCents(cfg.weeklySalaryCents,cfg.workDays,cfg.dailyHours,employeeId,attendance(c),dateKey(weekStart),dateKey(weekEnd),ts)
    }
    fun entries(c:Context,employeeId:String?=null):List<Entry>{
        val raw=prefs(c).getString(ENTRIES,"[]")?: "[]"
        return try{val a=JSONArray(raw);buildList{for(i in 0 until a.length()){val x=a.optJSONObject(i)?:continue
            val st=x.optString("status")
            val e=Entry(x.optString("id"),x.optString("employee"),x.optString("type"),x.optLong("amountCents").coerceAtLeast(0),
                x.optString("reason"),x.optString("description"),x.optLong("timestamp"),x.optString("periodKey"),x.optBoolean("settled"),x.optString("employeeId"),
                // Sin estado guardado (préstamo o consumo de antes de
                // este cambio, cuando el campo "status" no existía):
                // PENDIENTE, para que el patrón decida. Nunca se da
                // por autorizado un préstamo solo porque su registro
                // viejo no trae estado: ese fue el mecanismo del
                // préstamo de $500 que se leía APROBADO sin haberse
                // autorizado. Al guardar de nuevo, el estado
                // PENDIENTE queda escrito en el registro.
                // Sin marcador de entrega guardado: sin entregar
                // (false) cuando tampoco hay estado, porque no hay
                // evidencia de que el dinero salió; con estado
                // explícito se mantiene la regla vieja (entregado),
                // y en un consumo el marcador no se usa (siempre
                // true). En MIS SOLICITUDES ya no se ve como
                // "APROBADA · El dinero ya se entregó".
                if(st.isBlank())STATUS_PENDING else st,x.optString("statusNote"),x.optBoolean("cashDelivered",!(st.isBlank()&&x.optString("type")==TYPE_LOAN)),
                // Producto del consumo (decisión del dueño 2026-12-02
                // 11:22 CST): sin estos datos guardados no se sabría
                // qué devolver si se rechaza. Un consumo de antes de
                // este cambio no los trae: se leen vacíos.
                x.optString("productCode"),x.optInt("productQty"))
            if(employeeId.isNullOrBlank()||e.employeeId==employeeId)add(e)
        }}}catch(_:Exception){emptyList()}
    }
    private fun saveEntries(c:Context,items:List<Entry>):Boolean{
        val a=JSONArray();items.forEach{e->a.put(JSONObject().put("id",e.id).put("employeeId",e.employeeId).put("employee",e.employee).put("type",e.type)
            .put("amountCents",e.amountCents).put("reason",e.reason).put("description",e.description).put("timestamp",e.timestamp)
            .put("periodKey",e.periodKey).put("settled",e.settled).put("status",e.status).put("statusNote",e.statusNote).put("cashDelivered",e.cashDelivered).put("productCode",e.productCode).put("productQty",e.productQty))}
        return prefs(c).edit().putString(ENTRIES,a.toString()).commit()
    }
    /**
     * Días CON GOCE DE SUELDO de un trabajador: vacaciones o permisos
     * APROBADOS que el patrón marcó con goce (orden del dueño
     * 2026-12-06: el patrón elige con o sin goce al aprobar cada
     * día). Sin el dato (SeneAdmin viejo), las vacaciones se pagan y
     * los permisos no, como antes. Se distingue por el flag guardado
     * en WorkerTimeOff.
     */
    fun paidTimeOffDates(c:Context,employeeId:String):Set<String> =
        WorkerTimeOffCore.diasCubiertos(WorkerTimeOff.forWorker(c,employeeId).filter{it.conGoce})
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
     * Los días CON GOCE DE SUELDO aprobados se pagan a tarifa diaria
     * (orden del dueño 2026-12-06: el patrón elige con o sin goce al
     * aprobar cada permiso o vacación): cada día con goce dentro del
     * periodo vale un día completo, salvo que ese día ya tenga
     * registro de turno (entonces ya vale por sus minutos y no se
     * cuenta dos veces). Un día aprobado SIN goce vale $0, como
     * antes. Solo cuentan los días laborables de la semana
     * (workDaysOfWeek); si no se pasa la semana laboral, se cuentan
     * todos los días con goce del periodo. Lógica pura, sin teléfono:
     * se prueba sin Context.
     */
    fun earnedSoFarCents(weeklySalaryCents:Long,workDays:Int,dailyHours:Int,employeeId:String,attendance:List<Attendance>,periodStartMillis:Long,nowMillis:Long,paidTimeOffDates:Set<String> = emptySet(),workDaysOfWeek:Set<Int> = emptySet()):Long{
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
        // Días con goce de sueldo aprobados: un día completo cada uno.
        val fullDay=((weeklySalaryCents*dayMillis+weekMillis/2)/weekMillis)
        for(d in paidTimeOffDates){
            if(d<first||d>today)continue
            if(d in byDate)continue
            if(workDaysOfWeek.isNotEmpty()){
                val dow=Calendar.getInstance().apply{timeInMillis=parseDate(d)}.get(Calendar.DAY_OF_WEEK)
                if(dow !in workDaysOfWeek)continue
            }
            total+=fullDay
        }
        return total.coerceAtMost(weeklySalaryCents)
    }
    /** Lo devengado hasta ahora por un trabajador en el periodo en curso. */
    fun earnedSoFar(c:Context,employeeId:String,ts:Long=System.currentTimeMillis()):Long{
        val cfg=config(c,employeeId)?:return 0L
        // Inicio de semana (domingo), igual que el neto y que
        // SeneAdmin: el turno del sábado anterior pertenece al ciclo
        // ya pagado y no infla el tope del 50% (ver M12).
        return earnedSoFarCents(cfg.weeklySalaryCents,cfg.workDays,cfg.dailyHours,employeeId,attendance(c),payrollWeekStartMillis(ts,cfg.payDay),ts,paidTimeOffDates(c,employeeId),cfg.workDaysOfWeek)
    }
    /**
     * Neto al pagar de una semana (igual que createOrGetPayroll de
     * SeneAdmin): devengado menos descuentos, en orden faltas →
     * cierre anticipado → préstamo → consumo. El devengado es el
     * tiempo realmente trabajado ([earnedSoFarCents], igual que
     * SeneAdmin): un día sin registro vale $0, un día corto vale
     * menos, el turno abierto vale los minutos que lleva hasta
     * ahora, y cada día vale como mucho un día de sueldo. La base
     * por días transcurridos (accruedGrossCents) se quitó 2026-12-01:
     * contaba los días laborales como días completos aunque no
     * hubiera registro, sumaba horas extra por encima de la jornada
     * y el turno abierto valía $0. El total de descuentos nunca
     * pasa del 50% del devengado. Lo que no cupo de préstamo o
     * consumo NO se descuenta y NO pasa a la siguiente semana
     * (dueño 2026-12-01): al pagar el sábado el ciclo queda
     * cerrado y el siguiente empieza en cero. El arrastre
     * (carry-over F-14) se quitó 2026-12-01: lo que no cupo de
     * faltas o cierre anticipado tampoco se arrastra, esos días
     * ya pasaron, y lo que no cupo de préstamo o consumo queda
     * fuera de la nómina, sin deuda pendiente.
     * Las faltas se cuentan desde lo más tarde entre la creación del
     * perfil y su primer inicio de turno (decisión del dueño
     * 2026-12-02, igual que SeneAdmin): los días anteriores al primer
     * inicio de turno son "no tenía registro", no faltas.
     * Préstamos y consumos (dueño 2026-12-02; consumos desde la
     * decisión del dueño 2026-12-02 11:09 CST): solo descuentan los
     * APROBADOS por SeneAdmin. Una solicitud PENDIENTE no descuenta
     * nada y un RECHAZADO nunca descuenta. En el préstamo, además,
     * el dinero aún no se entregó mientras está en espera: el
     * efectivo sale de caja solo cuando el patrón lo autoriza
     * (corrección del dueño 2026-12-02 00:48 CST); si se rechaza,
     * no sale nada. En el consumo el producto ya salió del
     * inventario al pedirlo (ver PayrollActivities.consumptionForm):
     * la autorización solo decide si se descuenta de la nómina; si
     * se rechaza, el producto vuelve al inventario (decisión del
     * dueño 2026-12-02 11:22 CST, ver SeneSyncCore).
     * Lógica pura, sin teléfono: se prueba sin Context.
     */
    data class NetBreakdown(
        val grossCents:Long,val absenceCents:Long,val earlyExitCents:Long,
        val loanCents:Long,val consumptionCents:Long,val netCents:Long,
        val absenceCount:Int,val earlyExitMinutes:Long,
        val loanRawCents:Long,val consumptionRawCents:Long,
        // Préstamos en espera de autorización en la semana: no se
        // descuentan todavía (dueño 2026-12-02).
        val pendingLoanCents:Long = 0L,
        // Consumos en espera de autorización en la semana: tampoco se
        // descuentan todavía (dueño 2026-12-02 11:09 CST).
        val pendingConsumptionCents:Long = 0L
    )
    fun payrollNetCents(weeklySalaryCents:Long,workDays:Int,dailyHours:Int,workDaysOfWeek:Set<Int>,employeeId:String,createdAtMillis:Long?,attendance:List<Attendance>,entries:List<Entry>,weekStartMillis:Long,weekEndMillis:Long,nowMillis:Long,timeOffDates:Set<String> = emptySet(),paidTimeOffDates:Set<String> = emptySet()):NetBreakdown{
        val gross=earnedSoFarCents(weeklySalaryCents,workDays,dailyHours,employeeId,attendance,weekStartMillis,nowMillis,paidTimeOffDates,workDaysOfWeek)
        val weekStart=dateKey(weekStartMillis);val weekEnd=dateKey(weekEndMillis)
        val attended=attendance.filter{it.employeeId==employeeId&&it.startedAt>0L}.map{it.date}.toSet()
        val firstShift=attendance.filter{it.employeeId==employeeId&&it.startedAt>0L}.minOfOrNull{it.startedAt}?:0L
        // G8 (auditoría 2026-12-07): si la semana ya cerró (nowMillis
        // llegó al final del día de pago), ese día también puede ser
        // falta, igual que SeneAdmin (semana cerrada: end = periodEnd).
        // En la semana en curso hoy nunca se cuenta: el día no ha
        // terminado (SeneAdmin: hasta ayer).
        val weekClosed=nowMillis>=weekEndMillis+86399999L
        val absenceCount=countAbsences(weekStartMillis,createdAtMillis?:0L,nowMillis,workDaysOfWeek,attended,timeOffDates,firstShift,includeToday=weekClosed)
        val absenceRaw=absenceDeductionCents(weeklySalaryCents,workDays,absenceCount)
        val earlyDays=earlyExitByDay(weeklySalaryCents,workDays,dailyHours,employeeId,attendance,weekStart,weekEnd,nowMillis)
        val earlyRaw=earlyDays.sumOf{it.deductionCents}
        val earlyMinutes=earlyDays.sumOf{it.missingMinutes}
        // Sin arrastre (dueño 2026-12-01): un resto "carry-*" guardado
        // antes de quitar el arrastre nunca se cuenta: esos movimientos
        // los creaba settlePayroll con el id "carry-<empleado>-<fecha>-
        // LOAN/CONSUMPTION", nunca addRequest (que usa UUID), así que
        // filtrarlos por id no toca ningún préstamo o consumo real.
        // Solo las solicitudes APROBADAS descuentan; las PENDIENTES se
        // suman aparte para mostrarlas ("en espera") y las RECHAZADAS
        // no aparecen en ningún lado del neto.
        val weekEntries=entries.filter{it.employeeId==employeeId&&!it.settled&&!it.id.startsWith("carry-")&&(it.type==TYPE_LOAN||it.type==TYPE_CONSUMPTION)&&it.status!=STATUS_REJECTED&&dateKey(it.timestamp)>=weekStart&&dateKey(it.timestamp)<=weekEnd}
        val loanRaw=weekEntries.filter{it.type==TYPE_LOAN&&it.status==STATUS_APPROVED}.sumOf{it.amountCents}
        val pendingLoan=weekEntries.filter{it.type==TYPE_LOAN&&it.status==STATUS_PENDING}.sumOf{it.amountCents}
        val consumptionRaw=weekEntries.filter{it.type==TYPE_CONSUMPTION&&it.status==STATUS_APPROVED}.sumOf{it.amountCents}
        val pendingConsumption=weekEntries.filter{it.type==TYPE_CONSUMPTION&&it.status==STATUS_PENDING}.sumOf{it.amountCents}
        var room=gross/2L
        val absence=absenceRaw.coerceAtMost(room);room-=absence
        val early=earlyRaw.coerceAtMost(room);room-=early
        val loan=loanRaw.coerceAtMost(room);room-=loan
        val consumption=consumptionRaw.coerceAtMost(room)
        val net=(gross-absence-early-loan-consumption).coerceAtLeast(0L)
        return NetBreakdown(gross,absence,early,loan,consumption,net,absenceCount,earlyMinutes,loanRaw,consumptionRaw,pendingLoan,pendingConsumption)
    }
    /** Neto al pagar de la semana en curso, con su desglose. */
    fun payrollNet(c:Context,employeeId:String,ts:Long=System.currentTimeMillis()):NetBreakdown?{
        val cfg=config(c,employeeId)?:return null
        val weekEnd=payrollWeekEndMillis(ts,cfg.payDay);val weekStart=payrollWeekStartMillis(ts,cfg.payDay)
        return payrollNetCents(cfg.weeklySalaryCents,cfg.workDays,cfg.dailyHours,cfg.workDaysOfWeek,employeeId,effectiveCreatedAt(c,cfg),attendance(c),entries(c,employeeId),weekStart,weekEnd,ts,WorkerTimeOff.diasCubiertos(c,employeeId),paidTimeOffDates(c,employeeId))
    }
    /** Disponible para préstamos y consumos: 50% de lo devengado menos lo ya tomado en el periodo. */
    fun availableCents(earnedCents:Long,committedCents:Long):Long=(earnedCents/2-committedCents).coerceAtLeast(0L)
    fun capacity(c:Context,employeeId:String,ts:Long=System.currentTimeMillis()):Capacity{
        val cfg=config(c,employeeId)?:return Capacity(0,0,0,0)
        val absent=absences(c,employeeId,ts)
        // Descuento por falta redondeado por día (igual que en el neto).
        val deduction=absenceDeductionCents(cfg.weeklySalaryCents,cfg.workDays,absent);val early=earlyExitDeductionCents(c,employeeId,ts).coerceAtMost((cfg.weeklySalaryCents-deduction).coerceAtLeast(0));val adjusted=(cfg.weeklySalaryCents-deduction-early).coerceAtLeast(0)
        // Tope por tiempo trabajado: el límite es el 50% de lo devengado
        // hasta ahora, no del sueldo semanal completo. Si aún no ha
        // generado nada, el límite es 0 y no se puede pedir nada.
        // NOTA: un préstamo aprobado aquí SÍ puede quedar recortado
        // después en el neto: el tope del 50% es sobre el TOTAL de
        // descuentos y las faltas van primero, así que faltas que
        // vengan luego pueden comerse el espacio del préstamo. Lo
        // que no quepa ya no se descuenta ni pasa a la siguiente
        // semana (dueño 2026-12-01): queda fuera de la nómina,
        // sin deuda pendiente. El orden de descuentos de la nómina
        // (faltas, cierre anticipado, préstamo, consumo) no cambia.
        // Inicio de semana (domingo), igual que el neto y que
        // SeneAdmin: el turno del sábado anterior pertenece al ciclo
        // ya pagado y no infla el tope del 50%.
        val weekStartMillis=payrollWeekStartMillis(ts,cfg.payDay)
        val earned=earnedSoFarCents(cfg.weeklySalaryCents,cfg.workDays,cfg.dailyHours,employeeId,attendance(c),weekStartMillis,ts,paidTimeOffDates(c,employeeId),cfg.workDaysOfWeek)
        val limit=earned/2
        // Lo comprometido es de ESTA semana (domingo a sábado, igual
        // que el neto): lo pedido el sábado anterior ya es del ciclo
        // pagado y no reserva tope en este ciclo.
        // Las solicitudes PENDIENTES también ocupan lugar (reservado):
        // mientras el patrón no decide, ese dinero no se puede volver
        // a pedir. Un RECHAZADO libera su lugar. Vale igual para
        // préstamos y consumos (dueño 2026-12-02 11:09 CST).
        val weekStartKey=dateKey(weekStartMillis);val weekEndKey=dateKey(payrollWeekEndMillis(ts,cfg.payDay))
        val committed=entries(c,employeeId).filter{!it.settled&&it.status!=STATUS_REJECTED&&(it.type==TYPE_LOAN||it.type==TYPE_CONSUMPTION)&&dateKey(it.timestamp)>=weekStartKey&&dateKey(it.timestamp)<=weekEndKey}.sumOf{it.amountCents}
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
        // La solicitud nace PENDIENTE (dueño 2026-12-02; consumos
        // desde la decisión del dueño 2026-12-02 11:09 CST): no se
        // descuenta hasta que SeneAdmin la autorice.
        // El préstamo nace también SIN entregar el dinero
        // (cashDelivered=false, corrección del dueño 2026-12-02 00:48
        // CST): el efectivo sale de caja solo al autorizar, nunca al
        // pedirlo. El consumo no mueve efectivo: su marcador no se usa
        // y nace en true. El producto del consumo sí sale del
        // inventario al pedirlo (lo hace la pantalla, ver
        // PayrollActivities.consumptionForm): la autorización solo
        // decide si se descuenta de la nómina; si se rechaza, el
        // producto vuelve al inventario (decisión del dueño
        // 2026-12-02 11:22 CST). Por eso el código y la cantidad del
        // producto se guardan en el registro: sin ellos no se sabría
        // qué devolver al rechazar (ver consumptionReturn).
        val entry=Entry(UUID.randomUUID().toString(),cfg.employee,type,amountCents,reason.trim(),description.trim(),timestamp,periodKey(timestamp,cfg.payDay),false,employeeId,
            STATUS_PENDING,"",type!=TYPE_LOAN,productCode,productQty)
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
    /**
     * Ciclo al que pertenece un préstamo o un consumo cuando se
     * autoriza (decisión del dueño 2026-12-02 01:49 CST: "No permite
     * hasta el siguiente ciclo"; consumos desde la decisión del dueño
     * 2026-12-02 11:09 CST, misma regla). Si la semana de la solicitud
     * ya se pagó, no se puede autorizar en esa semana cerrada: la
     * solicitud queda en espera hasta el ciclo siguiente, y cuando
     * llega la autorización se descuenta en la nómina de ESE ciclo,
     * con el tope del 50% de ese ciclo y sin arrastrar nada de la
     * semana cerrada.
     *
     * El neto de cada semana solo mira los préstamos con fecha
     * dentro de esa semana (payrollNetCents filtra por timestamp),
     * así que un préstamo pedido en la semana pasada y autorizado
     * en esta no descontaría en ninguna de las dos si se quedara
     * con su fecha vieja: la semana pasada está cerrada y esta no
     * lo ve. Por eso al autorizar se mueve el préstamo al ciclo en
     * curso: su fecha pasa a ser el momento de la autorización y su
     * periodo el ciclo en curso. Con eso el neto de este ciclo lo
     * descuenta con el tope de este ciclo, la capacidad lo reserva
     * en este ciclo y al pagar este ciclo se liquida. De la semana
     * cerrada no se arrastra nada: ni lo devengado ni lo que no
     * cupo, porque el neto se calcula solo con la asistencia de
     * este ciclo.
     *
     * Si el préstamo ya está en el ciclo en curso (se pidió y se
     * autorizó en la misma semana), devuelve null: no se mueve
     * nada y se queda su fecha de pedido. Pura, sin teléfono.
     *
     * La semana de la solicitud solo se abandona cuando YA SE PAGÓ
     * (su fecha de cierre está en paidWeekEndKeys, ver
     * paidPayrollPeriods): si esa semana todavía no se pagó, la
     * solicitud conserva su fecha y su periodo originales, como hace
     * SeneAdmin, y se descuenta en la nómina de esa semana. Sin la
     * lista de semanas pagadas no se puede saber si ya se pagó: en
     * ese caso no se mueve nada (lo seguro es conservar la fecha).
     * Quien aplica la decisión debe llamar a la versión con Context
     * (que lee las semanas pagadas) o pasar la lista.
     */
    fun authorizedLoanCycle(entryTimestamp:Long,payDay:Int,nowMillis:Long,paidWeekEndKeys:Set<String>):Pair<Long,String>?{
        val weekStart=dateKey(payrollWeekStartMillis(nowMillis,payDay))
        val weekEnd=dateKey(payrollWeekEndMillis(nowMillis,payDay))
        val key=dateKey(entryTimestamp)
        if(key>=weekStart&&key<=weekEnd)return null
        // Solo se mueve al ciclo en curso si la semana de la
        // solicitud ya se pagó; si no, se queda en su semana.
        if(payrollWeekEndKey(entryTimestamp,payDay) !in paidWeekEndKeys)return null
        return nowMillis to periodKey(nowMillis,payDay)
    }
    /** Igual que la versión pura, leyendo las semanas ya pagadas. */
    fun authorizedLoanCycle(c:Context,employeeId:String,entryTimestamp:Long,payDay:Int,nowMillis:Long):Pair<Long,String>? =
        authorizedLoanCycle(entryTimestamp,payDay,nowMillis,paidPayrollPeriods(c,employeeId))
    /** Sin la lista de semanas pagadas no se mueve nada: sin
     * evidencia de que la semana ya se pagó, la solicitud conserva
     * su fecha y su periodo originales. Usar la versión con Context
     * al aplicar la decisión (ver SeneSync.applyRequestDecision). */
    fun authorizedLoanCycle(entryTimestamp:Long,payDay:Int,nowMillis:Long):Pair<Long,String>? =
        authorizedLoanCycle(entryTimestamp,payDay,nowMillis,emptySet())
    // ---- Nómina pendiente de pago (dueño 2026-12-06) ----
    // Una semana cerrada no se paga sola: la nómina queda PENDIENTE DE
    // PAGO hasta que el patrón confirma el pago. El cierre del ciclo el
    // sábado a medianoche NO pone la nómina en ceros ni la marca
    // pagada: la nómina pendiente sigue visible y se puede pagar en la
    // semana nueva. Solo la confirmación real del pago la marca PAGADA.
    // Como el neto se calcula al momento y no hay un registro de nómina
    // guardado, se anota aquí el periodo (fecha del sábado que cierra
    // la semana) de cada nómina ya pagada, por trabajador. Sin este
    // apunte VENTAS no sabría si una semana pasada ya se pagó o sigue
    // pendiente. El apunte no toca los montos: el devengado, el tope
    // del 50% y que nada se arrastre a la siguiente semana no cambian.
    private const val PAID_PAYROLL_PERIODS="paid_payroll_periods"
    fun paidPayrollPeriods(c:Context,employeeId:String):Set<String>{
        val raw=prefs(c).getString(PAID_PAYROLL_PERIODS,"{}")?:"{}"
        return try{val all=JSONObject(raw);val arr=all.optJSONArray(employeeId)?:return emptySet();(0 until arr.length()).mapNotNull{arr.optString(it).takeIf{it.isNotBlank()}}.toSet()}catch(_:Exception){emptySet()}
    }
    @Synchronized fun markPayrollPaid(c:Context,employeeId:String,periodKey:String):Boolean{
        if(employeeId.isBlank()||periodKey.isBlank())return false
        val raw=prefs(c).getString(PAID_PAYROLL_PERIODS,"{}")?:"{}"
        val all=try{JSONObject(raw)}catch(_:Exception){JSONObject()}
        val arr=all.optJSONArray(employeeId)?:JSONArray()
        if((0 until arr.length()).any{arr.optString(it)==periodKey})return true
        arr.put(periodKey);all.put(employeeId,arr)
        return prefs(c).edit().putString(PAID_PAYROLL_PERIODS,all.toString()).commit()
    }
    // ---- Decisión aprobada en SeneAdmin y pendiente de aplicar en
    // VENTAS (M22) ----
    // Cuando SeneAdmin ya autorizó un préstamo pero VENTAS todavía
    // no lo puede entregar (por ejemplo, la caja no alcanza o no hay
    // turno abierto), la decisión queda en espera y vuelve a bajar
    // sola, pero la solicitud sigue en PENDIENTE y nada dice que el
    // patrón ya la autorizó. Aquí se anota ese aviso, con palabras
    // simples, para que MIS SOLICITUDES lo muestre hasta que la
    // decisión se aplique de verdad. Al aplicar la decisión
    // (updateRequestStatus) el aviso se borra solo.
    private const val DEFERRED_DECISIONS="deferred_loan_decisions"
    @Synchronized fun markDecisionDeferred(c:Context,entryId:String,note:String):Boolean{
        if(entryId.isBlank()||note.isBlank())return false
        val raw=prefs(c).getString(DEFERRED_DECISIONS,"{}")?:"{}"
        val all=try{JSONObject(raw)}catch(_:Exception){JSONObject()}
        all.put(entryId,note.trim().take(200))
        return prefs(c).edit().putString(DEFERRED_DECISIONS,all.toString()).commit()
    }
    @Synchronized fun clearDecisionDeferred(c:Context,entryId:String):Boolean{
        if(entryId.isBlank())return false
        val raw=prefs(c).getString(DEFERRED_DECISIONS,"{}")?:"{}"
        val all=try{JSONObject(raw)}catch(_:Exception){JSONObject()}
        if(!all.has(entryId))return true
        all.remove(entryId)
        return prefs(c).edit().putString(DEFERRED_DECISIONS,all.toString()).commit()
    }
    /** Aviso guardado de una decisión aprobada y aún no aplicada, o "". */
    fun decisionDeferredNote(c:Context,entryId:String):String{
        if(entryId.isBlank())return ""
        val raw=prefs(c).getString(DEFERRED_DECISIONS,"{}")?:"{}"
        return try{JSONObject(raw).optString(entryId,"")}catch(_:Exception){""}
    }
    data class PendingPayroll(val periodKey:String,val settleTs:Long,val breakdown:NetBreakdown)
    /**
     * Nóminas pendientes de pago: semanas ya cerradas (su sábado ya
     * pasó) que todavía no se han pagado y que tienen algo que pagar
     * (M1, auditoría 2026-12-07): bruto mayor que cero, o préstamo o
     * consumo que descuente, igual que SeneAdmin
     * (reconstructClosedPendingPayrolls). Una semana cerrada con neto
     * $0 por descuentos sí se muestra (bruto mayor que cero): si no,
     * nunca se podría confirmar su pago y sus préstamos quedarían sin
     * liquidar. Una semana con bruto $0 y sin movimientos no se
     * muestra: el trabajador ni existía aún en esa semana.
     * La semana en curso NO sale aquí (todavía se está trabajando);
     * solo semanas cerradas. Ordenadas de la más vieja a la más
     * reciente: se paga primero la más vieja. Se revisan hasta 8
     * semanas atrás. El neto se calcula con la semana completa (el
     * sábado hasta las 23:59), igual que el de la semana en curso.
     */
    fun pendingPayrolls(c:Context,employeeId:String,ts:Long=System.currentTimeMillis()):List<PendingPayroll>{
        val cfg=config(c,employeeId)?:return emptyList()
        val paid=paidPayrollPeriods(c,employeeId)
        val out=ArrayList<PendingPayroll>()
        var weekEnd=payrollWeekEndMillis(ts,cfg.payDay)-7*24*3600*1000L
        repeat(8){
            val key=dateKey(weekEnd)
            if(key !in paid){
                val settleTs=weekEnd+86399999L
                val net=payrollNet(c,employeeId,settleTs)
                if(net!=null&&(net.grossCents>0L||net.loanCents>0L||net.consumptionCents>0L))out.add(PendingPayroll(key,settleTs,net))
            }
            weekEnd-=7*24*3600*1000L
        }
        return out.sortedBy{it.periodKey}
    }
    /**
     * Cierra la semana al pagar (dueño 2026-12-01): marca liquidados
     * los préstamos y consumos AUTORIZADOS de la semana y NADA pasa a la siguiente
     * semana: el resto de préstamo o consumo que el tope del 50% no
     * dejó descontar queda fuera de la nómina, sin deuda pendiente,
     * y el siguiente ciclo empieza en cero. El arrastre (carry-over
     * F-14, espejo de markPaid + carryOverCapRemainder de SeneAdmin)
     * se quitó 2026-12-01. Como limpieza, también borra cualquier
     * resto "carry-*" guardado antes del cambio, para que no quede
     * nada pendiente de la semana anterior. Devuelve el desglose
     * de la semana pagada, o null si no se pudo guardar.
     */
    @Synchronized fun settlePayroll(c:Context,employeeId:String,ts:Long=System.currentTimeMillis()):NetBreakdown?{
        val cfg=config(c,employeeId)?:return null
        val weekEnd=payrollWeekEndMillis(ts,cfg.payDay);val weekStart=payrollWeekStartMillis(ts,cfg.payDay)
        val breakdown=payrollNet(c,employeeId,ts)?:return null
        // Sin arrastre: no se crea ningún resto para la siguiente
        // semana. Se borran los restos "carry-*" guardados antes
        // del cambio, si los hubiera, para que el siguiente ciclo
        // empiece en cero.
        val all=entries(c).filterNot{it.employeeId==employeeId&&it.id.startsWith("carry-")}
        val weekStartKey=dateKey(weekStart);val weekEndKey=dateKey(weekEnd)
        val updated=all.map{if(it.employeeId==employeeId&&!it.settled&&(it.type==TYPE_LOAN||it.type==TYPE_CONSUMPTION)&&it.status==STATUS_APPROVED&&dateKey(it.timestamp)>=weekStartKey&&dateKey(it.timestamp)<=weekEndKey)it.copy(settled=true)else it}
        if(!saveEntries(c,updated))return null
        // Se anota el periodo como pagado (dueño 2026-12-06): solo así
        // la semana deja de aparecer como pendiente de pago. El periodo
        // es el sábado que cierra la semana.
        markPayrollPaid(c,employeeId,payrollWeekEndKey(ts,cfg.payDay))
        return breakdown
    }
    fun entriesForCurrentPeriod(c:Context,employeeId:String=activeId(c),ts:Long=System.currentTimeMillis()):List<Entry>{
        val cfg=config(c,employeeId)?:return emptyList();val key=periodKey(ts,cfg.payDay)
        return entries(c,employeeId).filter{it.periodKey==key&&!it.settled&&it.status!=STATUS_REJECTED}
    }
    /**
     * Texto simple del estado de una solicitud, para MIS SOLICITUDES
     * y el historial de MI NÓMINA (dueño 2026-12-02). Pura.
     * El texto dice también si el dinero ya se entregó o no
     * (corrección del dueño 2026-12-02 00:48 CST: el efectivo sale
     * de caja solo al autorizar, no al pedir):
     * - En espera: el dinero aún no se entregó.
     * - Aprobada: el dinero ya se entregó; salvo el resto de un
     *   apagado a mitad de escritura (APROBADO sin entregar), que
     *   lo dice tal cual, sin inventar la causa.
     * - Rechazada: no se entregó nada.
     * - Liquidada: ya se pagó esa semana (y el dinero se entregó,
     *   salvo el mismo resto de apagado).
     * Consumo (dueño 2026-12-02 11:09 CST): igual que el préstamo,
     * pero sin hablar de dinero entregado: el producto ya se llevó
     * el trabajador al pedirlo y la autorización solo decide si se
     * descuenta de la nómina (ver NOTAS §10); si se rechaza, el
     * producto vuelve al inventario (decisión del dueño 2026-12-02
     * 11:22 CST).
     * - En espera: EN ESPERA DE AUTORIZACIÓN.
     * - Aprobada: APROBADA (se descuenta de la nómina).
     * - Rechazada: RECHAZADA (no se descuenta nada).
     * - Liquidada: LIQUIDADA (ya se pagó esa semana).
     */
    fun entryStateText(e:Entry):String{
        if(e.type==TYPE_LOAN){
            if(e.settled)return if(e.cashDelivered)"LIQUIDADA" else "LIQUIDADA · El dinero aún no se entregó."
            return when(e.status){
                STATUS_PENDING->"EN ESPERA DE AUTORIZACIÓN · El dinero aún no se entregó."
                STATUS_APPROVED->if(e.cashDelivered)"APROBADA · El dinero ya se entregó." else "APROBADA · El dinero aún no se entregó."
                STATUS_REJECTED->"RECHAZADA · No se entregó dinero."
                else->"PENDIENTE"
            }
        }
        if(e.settled)return "LIQUIDADO"
        return when(e.status){
            STATUS_PENDING->"EN ESPERA DE AUTORIZACIÓN"
            STATUS_APPROVED->"APROBADA"
            STATUS_REJECTED->"RECHAZADA"
            else->"PENDIENTE"
        }
    }
    /**
     * ¿Alcanza la caja para entregar este préstamo? Pura. La caja se
     * pasa ya en centavos (Store.moneyToCents(Store.cashBalance)).
     * El importe debe ser mayor que cero y la caja debe cubrirlo
     * completo: nunca se entrega un préstamo a medias ni se deja la
     * caja en negativo. Se usa al autorizar (ver
     * SeneSyncCore.applyLoanDecision): si no cubre, la decisión no
     * se aplica, el préstamo sigue en espera y vuelve sola en el
     * próximo pull (decisión del dueño 2026-12-02 00:56 CST).
     */
    fun cashCovers(cashCents:Long,amountCents:Long):Boolean=
        amountCents>0L&&cashCents>=amountCents
    /**
     * Qué hay que devolver al inventario si se rechaza este consumo
     * (decisión del dueño 2026-12-02 11:22 CST). Pura, sin teléfono:
     * se prueba sin Context. Devuelve el código y la cantidad que
     * salieron del inventario al pedirlo, o null si no hay nada que
     * devolver: no es un consumo, no se guardó el producto (un
     * consumo pedido antes de este cambio no trae código ni cantidad)
     * o la cantidad no es mayor que cero. Con null no se inventa
     * nada: no se crea el producto ni se toca el inventario (ver
     * SeneSyncCore.returnConsumptionStock).
     */
    fun consumptionReturn(e:Entry):Pair<String,Int>?{
        if(e.type!=TYPE_CONSUMPTION)return null
        val code=e.productCode.trim()
        if(code.isBlank()||e.productQty<=0)return null
        return code to e.productQty
    }
    /**
     * Aplica la decisión del patrón a una solicitud en espera (camino
     * de vuelta, evento PR con R=S/N para un préstamo o CO con R=S/N
     * para un consumo; consumos desde la decisión del dueño
     * 2026-12-02 11:09 CST). Solo una solicitud PENDIENTE puede
     * cambiar: si ya tenía la misma decisión, no hace nada y devuelve
     * true (volver a aplicar la misma decisión deja lo mismo); si ya
     * tenía la decisión contraria, devuelve false. Una solicitud
     * liquidada ya no cambia.
     * cashDelivered, si viene, marca si el dinero ya se entregó en
     * efectivo (solo préstamos): al autorizar con caja suficiente es
     * true; false solo queda como resto de que el movimiento de caja
     * no se pudo anotar (o el teléfono se apagó a mitad de
     * escritura): con la decisión del dueño 2026-12-02 00:56 CST la
     * caja insuficiente ya NO marca APROBADO sin entregar, la
     * decisión queda en espera y vuelve sola (ver NOTAS §5). Al
     * rechazar no se usa (el préstamo nace sin entregar y así se
     * queda). En un consumo no se usa nunca. Si la misma decisión
     * vuelve a aplicarse, solo se actualiza el marcador de entrega
     * si cambió.
     * newTimestamp/newPeriodKey, si vienen, mueven la solicitud al
     * ciclo en curso (decisión del dueño 2026-12-02 01:49 CST, ver
     * authorizedLoanCycle): solo se usan al autorizar una solicitud
     * pedida en un ciclo anterior, para que se descuente en la
     * nómina de este ciclo y no en la semana cerrada. Se guardan
     * junto con el cambio de estado, en la misma escritura.
     */
    @Synchronized fun updateRequestStatus(c:Context,entryId:String,status:String,note:String="",cashDelivered:Boolean?=null,newTimestamp:Long?=null,newPeriodKey:String?=null):Boolean{
        if(status!=STATUS_APPROVED&&status!=STATUS_REJECTED)return false
        val all=entries(c)
        val old=all.firstOrNull{it.id==entryId}?:return false
        if(old.type!=TYPE_LOAN&&old.type!=TYPE_CONSUMPTION||old.settled)return false
        if(old.status==status){
            if(cashDelivered!=null&&old.cashDelivered!=cashDelivered){
                val updated=all.map{if(it.id==entryId)it.copy(cashDelivered=cashDelivered)else it}
                val ok=saveEntries(c,updated)
                if(ok)clearDecisionDeferred(c,entryId)
                return ok
            }
            return true
        }
        if(old.status!=STATUS_PENDING)return false
        val updated=all.map{if(it.id==entryId)it.copy(status=status,statusNote=note.trim().take(120),cashDelivered=cashDelivered?:old.cashDelivered,timestamp=newTimestamp?:it.timestamp,periodKey=newPeriodKey?:it.periodKey)else it}
        val ok=saveEntries(c,updated)
        // La decisión ya se aplicó: el aviso de "aprobada y aún no
        // entregada" ya no vale.
        if(ok)clearDecisionDeferred(c,entryId)
        return ok
    }
    // F-34 (resto): el texto se forma desde centavos enteros, sin Double.
    // El recorte a 0 se conserva: todos los llamados pasan montos de nómina
    // que por construcción son >= 0 (sueldo, descuentos con tope, neto).
    fun money(cents:Long):String{val c=cents.coerceAtLeast(0);return "$"+(c/100)+"."+String.format(Locale.US,"%02d",c%100)}
    const val TYPE_LOAN="LOAN"
    const val TYPE_CONSUMPTION="CONSUMPTION"
    // Estado de autorización de un préstamo o un consumo (dueño 2026-12-02;
    // consumos desde la decisión del dueño 2026-12-02 11:09 CST).
    const val STATUS_PENDING="PENDIENTE"
    const val STATUS_APPROVED="APROBADO"
    const val STATUS_REJECTED="RECHAZADO"
}
