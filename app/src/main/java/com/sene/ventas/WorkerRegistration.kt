package com.sene.ventas

/** Validación pura del formulario único "REGISTRAR TRABAJADOR". Sin Android, para poder probarla. */
object WorkerRegistration {
    /** Devuelve el mensaje de error, o null si los datos están bien. */
    fun validate(name:String,pin:String,confirmPin:String,hours:Int?,salaryCents:Long?,workDays:Set<Int>):String?{
        if(name.isBlank())return "Escribe el nombre"
        if(pin.length !in 4..8||pin.any{!it.isDigit()})return "El PIN debe tener de 4 a 8 dígitos"
        if(pin!=confirmPin)return "Los PIN no coinciden"
        if(hours==null||hours !in 1..24)return "Las horas deben ser de 1 a 24"
        if(salaryCents==null||salaryCents<=0)return "El sueldo debe ser mayor a 0"
        if(workDays.isEmpty())return "Selecciona al menos un día laboral"
        return null
    }
}
