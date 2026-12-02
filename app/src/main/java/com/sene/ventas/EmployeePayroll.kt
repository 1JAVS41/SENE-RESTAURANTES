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
        // La semana es la que termina el próximo día de pago (igual que
        // en el neto): el viernes de pago ya no se reinicia el conteo.
        val start=payrollWeekStartMillis(ts,cfg.payDay)
        val attended=attendance(c).filter{it.employeeId==employeeId&&it.startedAt>0}.map{it.date}.toSet()
        return countAbsences(start,created,ts,cfg.workDaysOfWeek,attended)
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

    /** Días laborales entre dos fechas (yyyy-MM-dd), ambas incluidas. */
    private fun countScheduledDays(firstDate:String,lastDate:String,workDaysOfWeek:Set<Int>):Int{
        if(firstDate.isBlank()||lastDate.isBlank()||firstDate>lastDate)return 0
        val cal=Calendar.getInstance().apply{timeInMillis=parseDate(firstDate)}
        val last=parseDate(lastDate);var count=0;var guard=0
        while(cal.timeInMillis<=last&&guard++<8){
            if(cal.get(Calendar.DAY_OF_WEEK) in workDaysOfWeek)count++
            cal.add(Calendar.DAY_OF_YEAR,1)
        }
        return count
    }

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
    /**
     * Devengado de la semana para la nómina al pagar (igual que
     * computeAccruedGross de SeneAdmin): sueldo base por los días
     * laborales ya transcurridos desde que empezó la semana (o desde
     * la creación del perfil, lo que sea después) + horas extra por
     * encima de la jornada + parcial del día en curso si el turno
     * sigue abierto (solo los turnos ya cerrados de hoy). Nunca es el
     * sueldo semanal completo: los días que aún no llegan no se pagan.
     * Lógica pura, sin teléfono: se prueba sin Context.
     */
    fun accruedGrossCents(weeklySalaryCents:Long,workDays:Int,dailyHours:Int,workDaysOfWeek:Set<Int>,employeeId:String,createdAtMillis:Long?,attendance:List<Attendance>,weekStartMillis:Long,weekEndMillis:Long,nowMillis:Long):Long{
        if(weeklySalaryCents<=0L||workDays<=0||dailyHours<=0||employeeId.isBlank()||workDaysOfWeek.isEmpty())return 0L
        val weekStart=dateKey(weekStartMillis);val weekEnd=dateKey(weekEndMillis)
        val createdDate=createdAtMillis?.takeIf{it>0L}?.let{dateKey(it)}?:""
        val payableStart=if(createdDate.isNotBlank()&&createdDate>weekStart)createdDate else weekStart
        val today=dateKey(nowMillis)
        val yesterday=Calendar.getInstance().apply{timeInMillis=nowMillis;add(Calendar.DAY_OF_YEAR,-1)}.let{dateKey(it.timeInMillis)}
        // El día de hoy solo cuenta si la jornada ya se cerró (todos
        // los turnos con entrada están cerrados); si sigue abierto, el
        // devengado llega hasta ayer y lo de hoy va como parcial.
        val todayRecords=attendance.filter{it.employeeId==employeeId&&it.date==today&&it.startedAt>0L}
        val todayClosed=todayRecords.isNotEmpty()&&todayRecords.all{it.closedAt>0L}
        val accruedEnd=if(todayClosed)minOf(today,weekEnd) else minOf(yesterday,weekEnd)
        val dayMillis=dailyHours*3600000L;val weekMillis=workDays.toLong()*dayMillis
        val payableDays=countScheduledDays(payableStart,weekEnd,workDaysOfWeek)
        val periodMaximum=((weeklySalaryCents*payableDays+workDays/2)/workDays).coerceAtMost(weeklySalaryCents)
        val accruedDays=if(accruedEnd<payableStart)0 else countScheduledDays(payableStart,accruedEnd,workDaysOfWeek)
        var gross=((weeklySalaryCents*accruedDays+workDays/2)/workDays).coerceAtMost(periodMaximum)
        // Horas extra: por día, lo que pasó de la jornada se paga al
        // mismo valor por hora, sin tarifa premium. Redondeo por día.
        if(accruedEnd>=payableStart){
            for((_,records) in attendance.filter{it.employeeId==employeeId&&it.startedAt>0L&&it.date>=payableStart&&it.date<=accruedEnd}.groupBy{it.date}){
                var worked=0L
                for(r in records){if(r.closedAt>0L){val end=minOf(r.closedAt,nowMillis);if(end>r.startedAt)worked+=(end-r.startedAt)}}
                val over=(worked-dayMillis).coerceAtLeast(0L)
                if(over>0L)gross+=((weeklySalaryCents*over+weekMillis/2)/weekMillis)
            }
        }
        // Parcial del día en curso: el turno sigue abierto; solo valen
        // los turnos ya cerrados de hoy, no las horas que faltan.
        if(todayRecords.any{it.closedAt<=0L}&&today>=payableStart&&today<=weekEnd){
            var partial=0L
            for(r in todayRecords){if(r.closedAt>0L){val end=minOf(r.closedAt,nowMillis);if(end>r.startedAt)partial+=(end-r.startedAt)}}
            if(partial>0L)gross+=((weeklySalaryCents*partial+weekMillis/2)/weekMillis)
        }
        return gross.coerceAtLeast(0L)
    }

    /**
     * Neto al pagar de una semana (igual que createOrGetPayroll de
     * SeneAdmin): devengado menos descuentos, en orden faltas →
     * cierre anticipado → préstamo → consumo. El total de descuentos
     * nunca pasa del 50% del devengado; lo que no cupo de préstamo o
     * consumo no se pierde: pasa a la siguiente semana (carryLoanCents
     * y carryConsumptionCents). Lo que no cupo de faltas o cierre
     * anticipado no se arrastra: esos días ya pasaron.
     * Lógica pura, sin teléfono: se prueba sin Context.
     */
    data class NetBreakdown(
        val grossCents:Long,val absenceCents:Long,val earlyExitCents:Long,
        val loanCents:Long,val consumptionCents:Long,val netCents:Long,
        val absenceCount:Int,val earlyExitMinutes:Long,
        val loanRawCents:Long,val consumptionRawCents:Long,
        val carryLoanCents:Long,val carryConsumptionCents:Long
    )
    fun payrollNetCents(weeklySalaryCents:Long,workDays:Int,dailyHours:Int,workDaysOfWeek:Set<Int>,employeeId:String,createdAtMillis:Long?,attendance:List<Attendance>,entries:List<Entry>,weekStartMillis:Long,weekEndMillis:Long,nowMillis:Long):NetBreakdown{
        val gross=accruedGrossCents(weeklySalaryCents,workDays,dailyHours,workDaysOfWeek,employeeId,createdAtMillis,attendance,weekStartMillis,weekEndMillis,nowMillis)
        val weekStart=dateKey(weekStartMillis);val weekEnd=dateKey(weekEndMillis)
        val attended=attendance.filter{it.employeeId==employeeId&&it.startedAt>0L}.map{it.date}.toSet()
        val absenceCount=countAbsences(weekStartMillis,createdAtMillis?:0L,nowMillis,workDaysOfWeek,attended)
        val absenceRaw=absenceDeductionCents(weeklySalaryCents,workDays,absenceCount)
        val earlyDays=earlyExitByDay(weeklySalaryCents,workDays,dailyHours,employeeId,attendance,weekStart,weekEnd,nowMillis)
        val earlyRaw=earlyDays.sumOf{it.deductionCents}
        val earlyMinutes=earlyDays.sumOf{it.missingMinutes}
        val weekEntries=entries.filter{it.employeeId==employeeId&&!it.settled&&(it.type==TYPE_LOAN||it.type==TYPE_CONSUMPTION)&&dateKey(it.timestamp)>=weekStart&&dateKey(it.timestamp)<=weekEnd}
        val loanRaw=weekEntries.filter{it.type==TYPE_LOAN}.sumOf{it.amountCents}
        val consumptionRaw=weekEntries.filter{it.type==TYPE_CONSUMPTION}.sumOf{it.amountCents}
        var room=gross/2L
        val absence=absenceRaw.coerceAtMost(room);room-=absence
        val early=earlyRaw.coerceAtMost(room);room-=early
        val loan=loanRaw.coerceAtMost(room);room-=loan
        val consumption=consumptionRaw.coerceAtMost(room)
        val net=(gross-absence-early-loan-consumption).coerceAtLeast(0L)
        return NetBreakdown(gross,absence,early,loan,consumption,net,absenceCount,earlyMinutes,loanRaw,consumptionRaw,(loanRaw-loan).coerceAtLeast(0L),(consumptionRaw-consumption).coerceAtLeast(0L))
    }
    /** Neto al pagar de la semana en curso, con su desglose. */
    fun payrollNet(c:Context,employeeId:String,ts:Long=System.currentTimeMillis()):NetBreakdown?{
        val cfg=config(c,employeeId)?:return null
        val weekEnd=payrollWeekEndMillis(ts,cfg.payDay);val weekStart=payrollWeekStartMillis(ts,cfg.payDay)
        return payrollNetCents(cfg.weeklySalaryCents,cfg.workDays,cfg.dailyHours,cfg.workDaysOfWeek,employeeId,effectiveCreatedAt(c,cfg),attendance(c),entries(c,employeeId),weekStart,weekEnd,ts)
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
    /**
     * Cierra la semana al pagar (igual que markPaid + carryOverCapRemainder
     * de SeneAdmin): marca liquidados los préstamos y consumos de la
     * semana y crea el resto de préstamo o consumo que el tope del 50%
     * no dejó descontar como movimiento pendiente de la siguiente
     * semana, con su cantidad exacta y por separado. El identificador
     * fijo evita duplicarlo si el pago se reintenta. Devuelve el
     * desglose de la semana pagada, o null si no se pudo guardar.
     */
    @Synchronized fun settlePayroll(c:Context,employeeId:String,ts:Long=System.currentTimeMillis()):NetBreakdown?{
        val cfg=config(c,employeeId)?:return null
        val weekEnd=payrollWeekEndMillis(ts,cfg.payDay);val weekStart=payrollWeekStartMillis(ts,cfg.payDay)
        val breakdown=payrollNet(c,employeeId,ts)?:return null
        val all=entries(c).toMutableList()
        val nextPayDay=Calendar.getInstance().apply{timeInMillis=weekEnd;add(Calendar.DAY_OF_YEAR,7)}.timeInMillis
        val nextKey=dateKey(nextPayDay)
        if(breakdown.carryLoanCents>0L){
            val id="carry-$employeeId-"+dateKey(weekEnd)+"-LOAN"
            if(all.none{it.id==id})all.add(Entry(id,cfg.employee,TYPE_LOAN,breakdown.carryLoanCents,"Resto pendiente","Resto pendiente de préstamo de la semana del "+dateKey(weekEnd),nextPayDay,nextKey,false,employeeId))
        }
        if(breakdown.carryConsumptionCents>0L){
            val id="carry-$employeeId-"+dateKey(weekEnd)+"-CONSUMPTION"
            if(all.none{it.id==id})all.add(Entry(id,cfg.employee,TYPE_CONSUMPTION,breakdown.carryConsumptionCents,"Resto pendiente","Resto pendiente de consumo de la semana del "+dateKey(weekEnd),nextPayDay,nextKey,false,employeeId))
        }
        val weekStartKey=dateKey(weekStart);val weekEndKey=dateKey(weekEnd)
        val updated=all.map{if(it.employeeId==employeeId&&!it.settled&&(it.type==TYPE_LOAN||it.type==TYPE_CONSUMPTION)&&dateKey(it.timestamp)>=weekStartKey&&dateKey(it.timestamp)<=weekEndKey)it.copy(settled=true)else it}
        if(!saveEntries(c,updated))return null
        return breakdown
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
