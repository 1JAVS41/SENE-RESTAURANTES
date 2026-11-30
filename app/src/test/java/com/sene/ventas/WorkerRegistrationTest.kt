package com.sene.ventas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar

class WorkerRegistrationTest {
    private val days=setOf(Calendar.MONDAY,Calendar.TUESDAY,Calendar.WEDNESDAY,Calendar.THURSDAY,Calendar.FRIDAY,Calendar.SATURDAY)

    @Test fun validFormPasses(){
        assertNull(WorkerRegistration.validate("Juan Pérez","1234","1234",8,350000L,days))
    }
    @Test fun blankNameFails(){
        assertEquals("Escribe el nombre",WorkerRegistration.validate("  ","1234","1234",8,350000L,days))
    }
    @Test fun pinMustBeFourDigits(){
        assertEquals("El PIN debe tener exactamente 4 dígitos",WorkerRegistration.validate("Juan","123","123",8,350000L,days))
        assertEquals("El PIN debe tener exactamente 4 dígitos",WorkerRegistration.validate("Juan","12a4","12a4",8,350000L,days))
    }
    @Test fun pinsMustMatch(){
        assertEquals("Los PIN no coinciden",WorkerRegistration.validate("Juan","1234","4321",8,350000L,days))
    }
    @Test fun hoursMustBe1To24(){
        assertEquals("Las horas deben ser de 1 a 24",WorkerRegistration.validate("Juan","1234","1234",0,350000L,days))
        assertEquals("Las horas deben ser de 1 a 24",WorkerRegistration.validate("Juan","1234","1234",25,350000L,days))
        assertEquals("Las horas deben ser de 1 a 24",WorkerRegistration.validate("Juan","1234","1234",null,350000L,days))
    }
    @Test fun salaryMustBePositive(){
        assertEquals("El sueldo debe ser mayor a 0",WorkerRegistration.validate("Juan","1234","1234",8,0L,days))
        assertEquals("El sueldo debe ser mayor a 0",WorkerRegistration.validate("Juan","1234","1234",8,null,days))
    }
    @Test fun atLeastOneWorkDay(){
        assertEquals("Selecciona al menos un día laboral",WorkerRegistration.validate("Juan","1234","1234",8,350000L,emptySet()))
    }
    @Test fun restDaysDerivedFromWorkDays(){
        assertEquals(listOf(Calendar.SUNDAY),EmployeePayroll.restDaysOfWeek(days))
        assertEquals(listOf(Calendar.SATURDAY,Calendar.SUNDAY),EmployeePayroll.restDaysOfWeek(setOf(Calendar.MONDAY,Calendar.TUESDAY,Calendar.WEDNESDAY,Calendar.THURSDAY,Calendar.FRIDAY)))
        assertEquals(emptyList<Int>(),EmployeePayroll.restDaysOfWeek(setOf(Calendar.SUNDAY,Calendar.MONDAY,Calendar.TUESDAY,Calendar.WEDNESDAY,Calendar.THURSDAY,Calendar.FRIDAY,Calendar.SATURDAY)))
    }
}
