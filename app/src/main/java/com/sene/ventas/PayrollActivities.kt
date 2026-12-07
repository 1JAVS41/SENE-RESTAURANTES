package com.sene.ventas

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.widget.*
import androidx.fragment.app.FragmentActivity
import com.google.zxing.integration.android.IntentIntegrator
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private fun FragmentActivity.payText(value:String,size:Float=16f,bold:Boolean=false)=TextView(this).apply{
 text=value;textSize=size;setTextColor(SENE_TEXT);typeface=Typeface.create("sans-serif",if(bold)Typeface.BOLD else Typeface.NORMAL);setPadding(16,13,16,13)
 background=android.graphics.drawable.GradientDrawable().apply{setColor(-1);cornerRadius=18f;setStroke(1,SENE_BORDER)}
}
private fun FragmentActivity.payInput(hintText:String,number:Boolean=false)=EditText(this).apply{
 hint=hintText;textSize=16f;setSingleLine(true);setPadding(16,13,16,13)
 background=android.graphics.drawable.GradientDrawable().apply{setColor(-1);cornerRadius=16f;setStroke(1,SENE_BORDER)}
 if(number)inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
}
private fun FragmentActivity.payButton(label:String,action:()->Unit)=LinearLayout(this).apply{
 orientation=LinearLayout.HORIZONTAL;gravity=android.view.Gravity.CENTER_VERTICAL;setPadding(18,15,18,15)
 background=android.graphics.drawable.GradientDrawable().apply{setColor(0xFFFFFFFF.toInt());cornerRadius=18f;setStroke(1,SENE_BORDER)}
 elevation=3f;isClickable=true;isFocusable=true
 addView(TextView(this@payButton).apply{text=label;textSize=15f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(SENE_TEXT)},LinearLayout.LayoutParams(0,-2,1f))
 addView(TextView(this@payButton).apply{text="›";textSize=25f;setTextColor(GREEN_MAIN)})
 setOnClickListener{action()}
}
private fun FragmentActivity.payPage(title:String)=LinearLayout(this).apply{
 orientation=1;setPadding(18,18,18,24);setBackgroundColor(SENE_BG)
 addView(payText("SENE VENTAS",21f,true));addView(payText(title,23f,true))
}
private fun FragmentActivity.payShow(root:LinearLayout){val scroll=ScrollView(this);scroll.addView(root);setContentView(scroll)}
private fun moneyCents(value:Double)=kotlin.math.round(value*100.0).toLong()
private fun stampPayroll()=SimpleDateFormat("dd/MM/yyyy HH:mm:ss",Locale("es","MX")).format(Date())

class PayrollRequestActivity:FragmentActivity(){
 private var scanCode="";private var codeField:EditText?=null
 private lateinit var workerId:String;private lateinit var workerName:String
 override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState)
  val shift=Store.shift(this);workerId=shift?.optString("employeeId").orEmpty();workerName=shift?.optString("worker").orEmpty()
  if(workerId.isBlank()||workerName.isBlank()){Toast.makeText(this,"Inicia turno con tu perfil para solicitar consumos o préstamos.",Toast.LENGTH_LONG).show();finish();return}
  draw()
 }
 private fun draw(){
  val root=payPage("SOLICITA");val cap=EmployeePayroll.capacity(this,workerId)
  root.addView(payText("TRABAJADOR: $workerName",16f,true))
  root.addView(payText("LÍMITE TOTAL (50% DE LO QUE LLEVAS GANADO)\nPréstamos y consumos juntos no pueden pasar la mitad de lo que llevas ganado en este periodo.\nLo que llevas ganado: "+EmployeePayroll.money(cap.earnedCents)+"\nDisponible: "+EmployeePayroll.money(cap.availableCents),18f,true))
  root.addView(payButton("CONSUMO"){consumptionForm()});root.addView(payButton("PRÉSTAMO"){loanForm()})
  root.addView(payButton("MIS SOLICITUDES"){startActivity(Intent(this,PayrollLoanRequestsActivity::class.java))})
  root.addView(payButton("MI NÓMINA"){startActivity(Intent(this,PayrollEmployeeActivity::class.java).putExtra("employee_id",workerId))})
  root.addView(payText("Los consumos y los préstamos se descuentan de la nómina solo cuando el patrón los autoriza en SeneAdmin. La caja solo baja cuando el patrón autoriza el préstamo y se entrega el dinero.",13f));payShow(root)
 }
 private fun consumptionForm(){
  val box=LinearLayout(this).apply{orientation=1;setPadding(20,8,20,8)}
  val code=payInput("Código del producto");codeField=code;val qty=payInput("Cantidad",true)
  box.addView(code);box.addView(payButton("ESCANEAR CÓDIGO"){IntentIntegrator(this).setPrompt("Escanea el producto").setBeepEnabled(true).initiateScan()});box.addView(qty)
  val d=AlertDialog.Builder(this).setTitle("SOLICITAR CONSUMO").setMessage("El consumo lo revisa el patrón en SeneAdmin. Mientras está en espera, no se descuenta de tu nómina: se descuenta solo cuando el patrón lo autorice.").setView(box).setPositiveButton("REVISAR",null).setNegativeButton("CANCELAR",null).create()
  d.setOnShowListener{d.getButton(-1).setOnClickListener{
   val q=qty.text.toString().toIntOrNull();val products=Store.products(this);var found:JSONObject?=null
   for(i in 0 until products.length()){val p=products.optJSONObject(i)?:continue;if(p.optString("code")==code.text.toString().trim()){found=p;break}}
   if(found==null){code.error="Producto no encontrado";return@setOnClickListener}
   if(q==null||q<=0||q>found.optInt("stock")){qty.error="Cantidad no disponible";return@setOnClickListener}
   val cents=moneyCents(found.optDouble("price")*q);val cap=EmployeePayroll.capacity(this,workerId)
   if(cents>cap.availableCents){Toast.makeText(this,if(cap.earnedCents<=0L)"Todavía no has ganado nada en este periodo. Trabaja primero y luego podrás pedir prestado o consumir." else "Disponible: "+EmployeePayroll.money(cap.availableCents),Toast.LENGTH_LONG).show();return@setOnClickListener}
   AlertDialog.Builder(this).setTitle("CONFIRMAR CONSUMO")
    .setMessage(found.optString("name")+"\nCantidad: $q\nImporte: "+EmployeePayroll.money(cents)+"\n\nQueda en espera de autorización del patrón. Se descontará de tu nómina solo cuando él lo autorice.")
    .setPositiveButton("CONFIRMAR"){_,_->
     // El producto sale del inventario AL PEDIRLO (decisión del dueño
     // 2026-12-02 11:09 CST, ver NOTAS §10): el trabajador ya se lo
     // lleva al confirmar. La autorización del patrón solo decide si
     // se descuenta de la nómina; si se rechaza, el producto VUELVE
     // al inventario (decisión del dueño 2026-12-02 11:22 CST, ver
     // SeneSyncCore.returnConsumptionStock).
     // L11 (auditoría 2026-12-07): el stock baja ANTES de emitir la
     // solicitud: si la app muere entre ambas, no queda un consumo
     // PENDIENTE en SeneAdmin con el producto todavía en inventario.
     val amount=found.optDouble("price")*q;found.put("stock",found.optInt("stock")-q);Store.saveProducts(this,products)
     val entry=EmployeePayroll.addRequest(this,EmployeePayroll.TYPE_CONSUMPTION,cents,description=found.optString("name")+" x$q",employeeId=workerId,productCode=found.optString("code"),productQty=q)
     if(entry==null){found.put("stock",found.optInt("stock")+q);Store.saveProducts(this,products);val cap2=EmployeePayroll.capacity(this,workerId);Toast.makeText(this,if(cap2.earnedCents<=0L)"Todavía no has ganado nada en este periodo. Trabaja primero y luego podrás pedir prestado o consumir." else "No se pudo registrar. Revisa el límite.",Toast.LENGTH_LONG).show();return@setPositiveButton}
     Store.addMove(this,JSONObject().put("type","EMPLOYEE_CONSUMPTION").put("ts",System.currentTimeMillis()).put("time",stampPayroll()).put("amount",amount).put("worker",workerName).put("employeeId",workerId).put("text","CONSUMO DE EMPLEADO: $workerName | "+found.optString("name")+" x$q | "+Store.money(amount)+" | Descuento de nómina"))
     Toast.makeText(this,"Consumo registrado, en espera de autorización. Se descontará de tu nómina cuando el patrón lo autorice.",Toast.LENGTH_LONG).show();draw()
    }.setNegativeButton("VOLVER",null).show()
   d.dismiss()
  }};d.show()
 }
 private fun loanForm(){
  val box=LinearLayout(this).apply{orientation=1;setPadding(20,8,20,8)}
  val reason=payInput("Motivo del préstamo");val amount=payInput("Cantidad $",true);box.addView(reason);box.addView(amount)
  val d=AlertDialog.Builder(this).setTitle("SOLICITAR PRÉSTAMO").setMessage("El préstamo lo revisa el patrón en SeneAdmin. Mientras está en espera, no se descuenta de tu nómina y el dinero aún no se entrega: se entrega solo cuando el patrón lo autorice.").setView(box).setPositiveButton("REVISAR",null).setNegativeButton("CANCELAR",null).create()
  d.setOnShowListener{d.getButton(-1).setOnClickListener{
   val value=parseAmount(amount.text.toString())
   if(reason.text.isBlank()){reason.error="Indica el motivo";return@setOnClickListener}
   if(value==null||value<=0){amount.error="Cantidad inválida";return@setOnClickListener}
   val cents=moneyCents(value);val cap=EmployeePayroll.capacity(this,workerId)
   if(cents>cap.availableCents){Toast.makeText(this,if(cap.earnedCents<=0L)"Todavía no has ganado nada en este periodo. Trabaja primero y luego podrás pedir prestado o consumir." else "Solo tienes "+EmployeePayroll.money(cap.availableCents)+" disponibles",Toast.LENGTH_LONG).show();return@setOnClickListener}
   AlertDialog.Builder(this).setTitle("CONFIRMAR PRÉSTAMO").setMessage("Motivo: "+reason.text+"\nImporte: "+Store.money(value)+"\nDisponible después: "+EmployeePayroll.money(cap.availableCents-cents)+"\n\nQueda en espera de autorización del patrón. El dinero se entrega solo cuando él lo autorice.")
    .setPositiveButton("CONFIRMAR Y REGISTRAR"){_,_->
     val entry=EmployeePayroll.addRequest(this,EmployeePayroll.TYPE_LOAN,cents,reason.text.toString(),employeeId=workerId)
     if(entry==null){val cap2=EmployeePayroll.capacity(this,workerId);Toast.makeText(this,if(cap2.earnedCents<=0L)"Todavía no has ganado nada en este periodo. Trabaja primero y luego podrás pedir prestado o consumir." else "No se pudo registrar el préstamo",Toast.LENGTH_LONG).show();return@setPositiveButton}
     // Corrección del dueño 2026-12-02 00:48 CST: al pedir el préstamo
     // el dinero NO sale de caja. Sale solo cuando el patrón lo
     // autoriza (SeneSyncCore.applyLoanDecision anota el movimiento
     // LOAN_DISBURSEMENT en ese momento). Si se rechaza, no sale nada.
     // Por eso al pedir ya NO se revisa la caja: la revisión de caja
     // que vale es la de al autorizar. Pedir más de lo que hay en caja
     // no se bloquea aquí; si al autorizar la caja no alcanza, la
     // decisión queda en espera y el dinero se entrega cuando haya
     // efectivo.
     Toast.makeText(this,"Préstamo registrado, en espera de autorización. El dinero se entrega cuando el patrón lo autorice.",Toast.LENGTH_LONG).show();draw()
    }.setNegativeButton("CANCELAR",null).show()
   d.dismiss()
  }};d.show()
 }
 override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){super.onActivityResult(requestCode,resultCode,data);val r=IntentIntegrator.parseActivityResult(requestCode,resultCode,data);if(r?.contents!=null){scanCode=r.contents;codeField?.setText(scanCode)}}
}

class PayrollLoanRequestsActivity:FragmentActivity(){
 private lateinit var workerId:String;private lateinit var workerName:String
 override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState)
  val shift=Store.shift(this);workerId=shift?.optString("employeeId").orEmpty();workerName=shift?.optString("worker").orEmpty()
  if(workerId.isBlank()||workerName.isBlank()){Toast.makeText(this,"Inicia turno con tu perfil para ver tus solicitudes.",Toast.LENGTH_LONG).show();finish();return}
  draw()
  // Al abrir, bajar las decisiones nuevas del patrón en segundo plano
  // y volver a dibujar la lista: el estado cambia solo, sin tocar nada.
  Thread{try{SyncTransport.pullReverseProfiles(this,ActivationApi.installationId(this))}catch(_:Exception){};runOnUiThread{if(!isFinishing)draw()}}.start()
 }
 private fun draw(){
  val root=payPage("MIS SOLICITUDES")
  root.addView(payText("TRABAJADOR: $workerName",16f,true))
  root.addView(payText("Aquí ves qué decidió el patrón sobre cada préstamo y cada consumo que pediste. Si dice EN ESPERA, todavía no lo ha revisado: el préstamo no se descuenta y el dinero aún no se entregó; el consumo tampoco se descuenta.",14f))
  val solicitudes=EmployeePayroll.entries(this,workerId).filter{it.type==EmployeePayroll.TYPE_LOAN||it.type==EmployeePayroll.TYPE_CONSUMPTION}.sortedByDescending{it.timestamp}
  if(solicitudes.isEmpty()){root.addView(payText("Todavía no has pedido ningún préstamo ni consumo."));payShow(root);return}
  solicitudes.forEach{e->
   val motivo=(e.reason.ifBlank{e.description}).ifBlank{"Sin motivo"}
   val note=if(e.status==EmployeePayroll.STATUS_REJECTED&&e.statusNote.isNotBlank())"\nMotivo del patrón: "+e.statusNote else ""
   // Aviso cuando el patrón ya autorizó pero el dinero aún no se
   // entregó en VENTAS: la decisión llegó aprobada y la entrega quedó
   // en espera (por ejemplo, la caja no alcanzaba o no había turno
   // abierto). El aviso guardado lo pone quien recibe la decisión;
   // el caso de aprobado sin entregar también se avisa aquí.
   val deferredNote=EmployeePayroll.decisionDeferredNote(this,e.id)
   val warning=when{
    deferredNote.isNotBlank()->"\nAviso: "+deferredNote
    e.type==EmployeePayroll.TYPE_LOAN&&e.status==EmployeePayroll.STATUS_APPROVED&&!e.cashDelivered->"\nAviso: el patrón ya autorizó este préstamo, pero el dinero aún no se entregó. Se entrega en cuanto haya efectivo en caja."
    else->""
   }
   root.addView(payText(SimpleDateFormat("dd/MM/yyyy HH:mm",Locale("es","MX")).format(Date(e.timestamp))+" · "+e.periodKey+"\n"+(if(e.type==EmployeePayroll.TYPE_LOAN)"PRÉSTAMO" else "CONSUMO")+" · "+motivo+" · "+EmployeePayroll.money(e.amountCents)+"\n"+EmployeePayroll.entryStateText(e)+note+warning))
  }
  payShow(root)
 }
}

class PayrollEmployeeActivity:FragmentActivity(){
 private var employeeId=""
 override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState);val active=Store.shift(this)?.optString("employeeId").orEmpty();employeeId=intent.getStringExtra("employee_id")?.takeIf{it.isNotBlank()}?:active
  if(employeeId.isBlank()){chooseEmployee();return}
  val profile=WorkerProfiles.all(this).firstOrNull{it.id==employeeId};if(profile==null){finish();return}
  authenticate(profile)
 }
 private fun chooseEmployee(){
  val profiles=WorkerProfiles.all(this);if(profiles.isEmpty()){Toast.makeText(this,"No hay trabajadores registrados.",Toast.LENGTH_LONG).show();finish();return}
  AlertDialog.Builder(this).setTitle("SELECCIONA TU PERFIL").setItems(profiles.map{it.name}.toTypedArray()){_,i->employeeId=profiles[i].id;authenticate(profiles[i])}.setOnCancelListener{finish()}.show()
 }
 private fun authenticate(p:WorkerProfiles.Profile){
  val pin=payInput("PIN personal de 4 a 8 dígitos",true).apply{inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD}
  val d=AlertDialog.Builder(this).setTitle("MI NÓMINA · "+p.name).setMessage("Introduce tu PIN personal para consultar únicamente tus datos.").setView(pin).setPositiveButton("ENTRAR",null).setNegativeButton("CANCELAR"){_,_->finish()}.create()
  d.setOnShowListener{d.getButton(-1).setOnClickListener{if(!WorkerProfiles.verify(p,pin.text.toString())){pin.error="PIN incorrecto";pin.text?.clear()}else{d.dismiss();draw()}}};d.show()
 }
 private fun draw(){
  val cfg=EmployeePayroll.config(this,employeeId);val root=payPage("MI NÓMINA");val name=WorkerProfiles.all(this).firstOrNull{it.id==employeeId}?.name.orEmpty()
  root.addView(payText("TRABAJADOR: $name",16f,true))
  if(cfg==null){root.addView(payText("El patrón aún no configuró tu sueldo y días laborables."));payShow(root);return}
  val netPay=EmployeePayroll.payrollNet(this,employeeId)
  if(netPay==null){payShow(root);return}
  // Nómina pendiente de pago de semanas cerradas (dueño 2026-12-06):
  // al cerrar el ciclo el sábado a medianoche la nómina no se pone
  // en ceros ni se marca pagada: sigue aquí con su monto hasta que el
  // patrón confirme el pago. La semana en curso se muestra aparte,
  // abajo, como siempre.
  EmployeePayroll.pendingPayrolls(this,employeeId).forEach{pend->
   root.addView(payText("NÓMINA PENDIENTE DE PAGO\nPeriodo terminado el "+pend.periodKey+"\nSueldo ganado: "+EmployeePayroll.money(pend.breakdown.grossCents)+"\nDescuentos: "+EmployeePayroll.money(pend.breakdown.absenceCents+pend.breakdown.earlyExitCents+pend.breakdown.loanCents+pend.breakdown.consumptionCents)+"\nTOTAL PENDIENTE: "+EmployeePayroll.money(pend.breakdown.netCents)+"\nEl patrón aún no confirma el pago.",20f,true))
  }
  val abs=netPay.absenceCount;val absenceDeduction=netPay.absenceCents
  val earlyMinutes=netPay.earlyExitMinutes;val earlyDeduction=netPay.earlyExitCents
  val consumption=netPay.consumptionCents;val loans=netPay.loanCents;val net=netPay.netCents
  val work=cfg.workDaysOfWeek.sortedBy{if(it==Calendar.SUNDAY)0 else it}.joinToString(", "){dayName(it)}
  val rest=(Calendar.SUNDAY..Calendar.SATURDAY).filter{it !in cfg.workDaysOfWeek}.joinToString(", "){dayName(it)}
  root.addView(payText("SUELDO GANADO ESTA SEMANA\n"+EmployeePayroll.money(netPay.grossCents),22f,true))
  root.addView(payText("DÍAS LABORABLES: $work\nDESCANSOS: "+rest.ifBlank{"Ninguno"}+"\nDía de pago: "+dayName(cfg.payDay)))
  root.addView(payText("Faltas: $abs\nDescuento por faltas: "+EmployeePayroll.money(absenceDeduction)+"\nSalidas anticipadas: $earlyMinutes minutos\nDescuento por salidas anticipadas: "+EmployeePayroll.money(earlyDeduction)+"\nConsumos que se descuentan: "+EmployeePayroll.money(consumption)+"\nPréstamos que se descuentan: "+EmployeePayroll.money(loans)))
  if(netPay.pendingLoanCents>0L)root.addView(payText("PRÉSTAMOS EN ESPERA DE AUTORIZACIÓN\n"+EmployeePayroll.money(netPay.pendingLoanCents)+"\nNo se descuentan hasta que el patrón los autorice, y el dinero tampoco se entrega hasta entonces. Revísalos en MIS SOLICITUDES."))
  if(netPay.pendingConsumptionCents>0L)root.addView(payText("CONSUMOS EN ESPERA DE AUTORIZACIÓN\n"+EmployeePayroll.money(netPay.pendingConsumptionCents)+"\nNo se descuentan hasta que el patrón los autorice. Revísalos en MIS SOLICITUDES."))
  val notDiscounted=netPay.loanRawCents+netPay.consumptionRawCents-netPay.loanCents-netPay.consumptionCents
  if(notDiscounted>0L)root.addView(payText("LO QUE NO CUPO EN EL TOPE\n"+EmployeePayroll.money(notDiscounted)+"\nNo se descuenta y no pasa a la siguiente semana."))
  root.addView(payText("TOTAL A RECIBIR\n"+EmployeePayroll.money(net),24f,true))
  root.addView(payText("HISTORIAL COMPLETO",17f,true))
  EmployeePayroll.entries(this,employeeId).sortedByDescending{it.timestamp}.forEach{e->root.addView(payText(SimpleDateFormat("dd/MM/yyyy HH:mm",Locale("es","MX")).format(Date(e.timestamp))+" · "+e.periodKey+"\n"+(if(e.type==EmployeePayroll.TYPE_LOAN)"PRÉSTAMO" else "CONSUMO")+" · "+(e.reason.ifBlank{e.description})+" · "+EmployeePayroll.money(e.amountCents)+"\n"+EmployeePayroll.entryStateText(e)))}
  payShow(root)
 }
 private fun dayName(d:Int)=listOf("","Domingo","Lunes","Martes","Miércoles","Jueves","Viernes","Sábado").getOrElse(d){"-"}
}

class PayrollAdminActivity:FragmentActivity(){
 private fun showWorkersScreen(root:LinearLayout){
  val scroll=ScrollView(this).apply{
   isFillViewport=true
   clipToPadding=false
   setPadding(0,0,0,(resources.displayMetrics.density*40).toInt())
   addView(root)
  }
  window.decorView.setPadding(0,0,0,0)
  setContentView(scroll)
 }
 override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState);draw()}
 private fun draw(){
  val manage=intent.getBooleanExtra("manage_workers",false)
  val profiles=WorkerProfiles.all(this)
  val root=payPage(if(manage)"MIS TRABAJADORES" else "CONSULTAR NÓMINA")
  if(profiles.isEmpty()&&!manage){
   root.addView(payText("Todavía no hay trabajadores registrados."))
   payShow(root)
   return
  }
  if(manage){
   root.addView(payText("Selecciona un empleado para configurar sus horas, días laborales, sueldo semanal y día de pago.",14f))
   root.addView(payButton("＋  AGREGAR TRABAJADOR"){addWorkerProfile()})
   if(profiles.isEmpty()){
    root.addView(payText("Aún no hay perfiles. Registra aquí al primer trabajador y entrégale su nombre y PIN de acceso."))
    root.addView(payButton("VOLVER A SOY PATRÓN"){finish()})
    showWorkersScreen(root)
    return
   }
   root.addView(payText("EMPLEADOS REGISTRADOS",17f,true))
   profiles.forEach{p->
    root.addView(payButton("👤  "+p.name){
     intent.putExtra("employee_id",p.id)
     drawEmployee(p.id)
    })
   }
   root.addView(payButton("VOLVER A SOY PATRÓN"){finish()})
   showWorkersScreen(root)
   return
  }
  val selectedId=intent.getStringExtra("employee_id")?.takeIf{id->profiles.any{it.id==id}}?:profiles.first().id
  val profile=profiles.first{it.id==selectedId};val old=EmployeePayroll.config(this,selectedId)
  val spinner=Spinner(this).apply{adapter=ArrayAdapter(this@PayrollAdminActivity,android.R.layout.simple_spinner_dropdown_item,profiles.map{it.name});setSelection(profiles.indexOf(profile))}
  root.addView(payText("SELECCIONA TRABAJADOR",16f,true));root.addView(spinner)
  root.addView(payButton("CARGAR PERFIL SELECCIONADO"){startActivity(Intent(this,PayrollAdminActivity::class.java).putExtra("employee_id",profiles[spinner.selectedItemPosition].id));finish()})
  addEmployeeConfiguration(root,profile,old,selectedId,false)
  payShow(root)
 }
 private fun drawEmployee(employeeId:String){
  val profile=WorkerProfiles.all(this).firstOrNull{it.id==employeeId}?:run{draw();return}
  val old=EmployeePayroll.config(this,employeeId)
  val root=payPage("MIS TRABAJADORES")
  root.addView(payButton("← LISTA DE EMPLEADOS"){draw()})
  root.addView(payText("EMPLEADO SELECCIONADO",15f,true))
  root.addView(payText("👤  "+profile.name,20f,true))
  addEmployeeConfiguration(root,profile,old,employeeId,true)
  showWorkersScreen(root)
 }
 private fun addWorkerProfile(){
  val dayLabels=mapOf(Calendar.SUNDAY to "Domingo",Calendar.MONDAY to "Lunes",Calendar.TUESDAY to "Martes",Calendar.WEDNESDAY to "Miércoles",Calendar.THURSDAY to "Jueves",Calendar.FRIDAY to "Viernes",Calendar.SATURDAY to "Sábado")
  val root=payPage("REGISTRAR TRABAJADOR")
  val name=payInput("Nombre completo del trabajador")
  val phone=payInput("Número de celular (opcional)",true).apply{inputType=android.text.InputType.TYPE_CLASS_PHONE}
  val role=payInput("Puesto (opcional)")
  val pin=payInput("Crea un PIN personal de 4 a 8 dígitos",true).apply{inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD}
  val confirm=payInput("Confirma el PIN de 4 a 8 dígitos",true).apply{inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD}
  val hours=payInput("Horas diarias (1 a 24)",true).apply{setText("8")}
  val salary=payInput("Sueldo semanal $",true)
  val days=listOf(Calendar.MONDAY,Calendar.TUESDAY,Calendar.WEDNESDAY,Calendar.THURSDAY,Calendar.FRIDAY,Calendar.SATURDAY,Calendar.SUNDAY)
  val labels=listOf("Lunes","Martes","Miércoles","Jueves","Viernes","Sábado","Domingo")
  val defaultDays=setOf(Calendar.MONDAY,Calendar.TUESDAY,Calendar.WEDNESDAY,Calendar.THURSDAY,Calendar.FRIDAY,Calendar.SATURDAY)
  val checks=days.mapIndexed{i,d->d to CheckBox(this).apply{text=labels[i];textSize=15f;setTextColor(SENE_TEXT);isChecked=d in defaultDays}}
  val restValue=payText("Domingo",16f)
  fun updateRest(){
   val chosen=checks.filter{it.second.isChecked}.map{it.first}.toSet()
   val rest=EmployeePayroll.restDaysOfWeek(chosen)
   restValue.text=if(rest.isEmpty())"Ninguno (trabaja todos los días)" else rest.joinToString(", "){dayLabels[it].orEmpty()}
  }
  checks.forEach{it.second.setOnCheckedChangeListener{_,_->updateRest()}}
  val payLabels=listOf("Domingo","Lunes","Martes","Miércoles","Jueves","Viernes","Sábado")
  val pay=Spinner(this).apply{adapter=ArrayAdapter(this@PayrollAdminActivity,android.R.layout.simple_spinner_dropdown_item,payLabels);setSelection(Calendar.SATURDAY-Calendar.SUNDAY)}
  root.addView(payText("PERFIL DEL TRABAJADOR",17f,true));root.addView(name);root.addView(phone);root.addView(role);root.addView(pin);root.addView(confirm)
  root.addView(payText("HORARIO Y SUELDO",17f,true));root.addView(hours);root.addView(salary)
  root.addView(payText("SELECCIONA LOS DÍAS QUE TRABAJA",16f,true));checks.forEach{root.addView(it.second)}
  root.addView(payText("DÍA DE DESCANSO (SE CALCULA SOLO)"));root.addView(restValue)
  root.addView(payText("DÍA DE PAGO"));root.addView(pay)
  root.addView(payButton("GUARDAR"){
   val h=hours.text.toString().toIntOrNull()
   val s=parseAmount(salary.text.toString())
   if(s==null){Toast.makeText(this,"Escribe un sueldo válido con máximo 2 decimales.",Toast.LENGTH_LONG).show();return@payButton}
   val cents=moneyCents(s)
   val chosen=checks.filter{it.second.isChecked}.map{it.first}.toSet()
   val error=WorkerRegistration.validate(name.text.toString(),pin.text.toString(),confirm.text.toString(),h,cents,chosen)
   if(error!=null){Toast.makeText(this,error,Toast.LENGTH_LONG).show();return@payButton}
   val profile=WorkerProfiles.create(this,name.text.toString(),phone.text.toString(),pin.text.toString(),role.text.toString())
   if(profile==null){Toast.makeText(this,"Ese nombre ya existe o no se pudo guardar.",Toast.LENGTH_LONG).show();return@payButton}
   val cfg=EmployeePayroll.Config(profile.name,h!!,cents!!,chosen.size,EmployeePayroll.restDaysOfWeek(chosen).firstOrNull()?:Calendar.SUNDAY,Calendar.SUNDAY+pay.selectedItemPosition,chosen,profile.id,System.currentTimeMillis())
   if(!EmployeePayroll.saveConfig(this,cfg)){Toast.makeText(this,"El perfil se creó pero no se pudo guardar su configuración. Ábrelo en la lista para completarla.",Toast.LENGTH_LONG).show();draw();return@payButton}
   try{SeneSync.emitWorkerProfile(this,profile,cfg)}catch(_:Exception){}
   // Envío inmediato: el perfil viaja luego luego, sin esperar el ciclo de 3 h.
   try{val sendId=ActivationApi.installationId(this);val sendPackage=SeneSync.buildAndSavePackage(this,sendId);if(sendPackage!=null)SyncTransport.sendPackageBestEffort(this,sendPackage,sendId)}catch(_:Exception){}
   val daysText=chosen.sortedBy{if(it==Calendar.SUNDAY)0 else it}.joinToString(", "){dayLabels[it].orEmpty()}
   AlertDialog.Builder(this).setTitle("TRABAJADOR REGISTRADO").setMessage("Entrega estos datos al trabajador:\n\nNOMBRE: "+profile.name+"\nPIN DE ACCESO: "+pin.text.toString()+"\nTELÉFONO: "+profile.phone.ifBlank{"No registrado"}+"\nSUELDO SEMANAL: "+EmployeePayroll.money(cents)+"\nDÍAS: "+daysText+"\n\nEl PIN no volverá a mostrarse después de cerrar este aviso.").setPositiveButton("ENTENDIDO"){_,_->draw()}.setCancelable(false).show()
  })
  root.addView(payButton("CANCELAR"){draw()})
  updateRest()
  showWorkersScreen(root)
 }

 private fun addEmployeeConfiguration(root:LinearLayout,profile:WorkerProfiles.Profile,old:EmployeePayroll.Config?,selectedId:String,manage:Boolean){
  val name=payInput("Nombre del empleado").apply{setText(profile.name);isEnabled=false}
  val role=payInput("Puesto (opcional)").apply{setText(profile.role)}
  val hours=payInput("Horas diarias (1 a 24)",true).apply{setText((old?.dailyHours?:8).toString())}
  val salary=payInput("Sueldo semanal $",true).apply{old?.let{setText(String.format(Locale.US,"%.2f",it.weeklySalaryCents/100.0))}}
  val days=listOf(Calendar.SUNDAY,Calendar.MONDAY,Calendar.TUESDAY,Calendar.WEDNESDAY,Calendar.THURSDAY,Calendar.FRIDAY,Calendar.SATURDAY)
  val labels=listOf("Domingo","Lunes","Martes","Miércoles","Jueves","Viernes","Sábado")
  val selected=old?.workDaysOfWeek?:setOf(Calendar.MONDAY,Calendar.TUESDAY,Calendar.WEDNESDAY,Calendar.THURSDAY,Calendar.FRIDAY,Calendar.SATURDAY)
  val checks=days.mapIndexed{i,d->d to CheckBox(this).apply{text=labels[i];textSize=15f;setTextColor(SENE_TEXT);isChecked=d in selected}}
  val pay=Spinner(this).apply{adapter=ArrayAdapter(this@PayrollAdminActivity,android.R.layout.simple_spinner_dropdown_item,labels);setSelection((old?.payDay?:Calendar.SATURDAY)-Calendar.SUNDAY)}
  root.addView(payText("CONFIGURACIÓN DEL EMPLEADO",17f,true));root.addView(name);root.addView(role);root.addView(hours);root.addView(salary)
  root.addView(payText("SELECCIONA LOS DÍAS QUE TRABAJA",16f,true));checks.forEach{root.addView(it.second)}
  root.addView(payText("Los días no seleccionados se consideran descanso."));root.addView(payText("DÍA DE PAGO"));root.addView(pay)
  root.addView(payButton("GUARDAR CONFIGURACIÓN"){
   val h=hours.text.toString().toIntOrNull();val s=parseAmount(salary.text.toString());val chosen=checks.filter{it.second.isChecked}.map{it.first}.toSet()
   if(h==null||h !in 1..24||s==null||s<=0||chosen.isEmpty()){Toast.makeText(this,"Revisa horas, sueldo y días laborables.",Toast.LENGTH_LONG).show();return@payButton}
   val cfg=EmployeePayroll.Config(profile.name,h,moneyCents(s),chosen.size,(Calendar.SUNDAY..Calendar.SATURDAY).firstOrNull{it !in chosen}?:Calendar.SUNDAY,Calendar.SUNDAY+pay.selectedItemPosition,chosen,profile.id,old?.createdAt?:System.currentTimeMillis())
   if(EmployeePayroll.saveConfig(this,cfg)){try{WorkerProfiles.updateRole(this,selectedId,role.text.toString())}catch(_:Exception){};try{SeneSync.emitWorkerProfile(this,profile.copy(role=role.text.toString().trim()),cfg)}catch(_:Exception){};try{val sendId=ActivationApi.installationId(this);val sendPackage=SeneSync.buildAndSavePackage(this,sendId);if(sendPackage!=null)SyncTransport.sendPackageBestEffort(this,sendPackage,sendId)}catch(_:Exception){};Toast.makeText(this,"Nómina de "+profile.name+" guardada.",Toast.LENGTH_LONG).show();if(manage)drawEmployee(selectedId)else draw()}else Toast.makeText(this,"No se pudo guardar.",Toast.LENGTH_LONG).show()
  })
  val cfg=EmployeePayroll.config(this,selectedId)
  if(cfg!=null){
   val netPay=EmployeePayroll.payrollNet(this,selectedId)
   if(netPay!=null){
   val abs=netPay.absenceCount;val absenceDeduction=netPay.absenceCents
   val earlyMinutes=netPay.earlyExitMinutes;val earlyDeduction=netPay.earlyExitCents
   val cons=netPay.consumptionCents;val loans=netPay.loanCents
   val cap=EmployeePayroll.capacity(this,selectedId);val net=netPay.netCents
   root.addView(payText("RESUMEN DEL PERIODO · "+profile.name,17f,true))
   root.addView(payText("Sueldo ganado esta semana: "+EmployeePayroll.money(netPay.grossCents)+"\nFaltas: $abs · Descuento: "+EmployeePayroll.money(absenceDeduction)+"\nSalidas anticipadas: $earlyMinutes minutos · Descuento: "+EmployeePayroll.money(earlyDeduction)+"\nConsumos que se descuentan: "+EmployeePayroll.money(cons)+"\nPréstamos que se descuentan: "+EmployeePayroll.money(loans)+"\nTotal descuentos: "+EmployeePayroll.money(absenceDeduction+earlyDeduction+cons+loans)+"\nNeto estimado: "+EmployeePayroll.money(net),17f,true))
   if(netPay.pendingLoanCents>0L)root.addView(payText("PRÉSTAMOS EN ESPERA DE AUTORIZACIÓN: "+EmployeePayroll.money(netPay.pendingLoanCents)+"\nNo se descuentan hasta que los autorices en SeneAdmin, y el dinero tampoco sale de caja hasta entonces.",17f,true))
   if(netPay.pendingConsumptionCents>0L)root.addView(payText("CONSUMOS EN ESPERA DE AUTORIZACIÓN: "+EmployeePayroll.money(netPay.pendingConsumptionCents)+"\nNo se descuentan hasta que los autorices en SeneAdmin.",17f,true))
   val notDiscounted=netPay.loanRawCents+netPay.consumptionRawCents-netPay.loanCents-netPay.consumptionCents
   if(notDiscounted>0L)root.addView(payText("LO QUE NO CUPO EN EL TOPE: "+EmployeePayroll.money(notDiscounted)+"\nNo se descuenta y no pasa a la siguiente semana.",17f,true))
   root.addView(payText("LÍMITE DEL 50% (DE LO GANADO)\nGanado en el periodo: "+EmployeePayroll.money(cap.earnedCents)+"\nComprometido: "+EmployeePayroll.money(cap.committedCents)+"\nDisponible: "+EmployeePayroll.money(cap.availableCents)))
   // Nóminas pendientes de pago de semanas cerradas (dueño
   // 2026-12-06): no se ponen en ceros al cerrar el ciclo, siguen
   // aquí con su monto hasta que se confirme el pago.
   val pendingPayrolls=EmployeePayroll.pendingPayrolls(this,selectedId)
   pendingPayrolls.forEach{pend->
    root.addView(payText("NÓMINA PENDIENTE DE PAGO · Periodo terminado el "+pend.periodKey+"\nSueldo ganado: "+EmployeePayroll.money(pend.breakdown.grossCents)+"\nDescuentos: "+EmployeePayroll.money(pend.breakdown.absenceCents+pend.breakdown.earlyExitCents+pend.breakdown.loanCents+pend.breakdown.consumptionCents)+"\nTOTAL PENDIENTE: "+EmployeePayroll.money(pend.breakdown.netCents)+"\nTodavía no se confirma el pago.",18f,true))
   }
   root.addView(payText("HISTORIAL COMPLETO",17f,true))
   EmployeePayroll.entries(this,selectedId).sortedByDescending{it.timestamp}.forEach{e->root.addView(payText(SimpleDateFormat("dd/MM/yyyy HH:mm",Locale("es","MX")).format(Date(e.timestamp))+" · "+e.periodKey+"\n"+(if(e.type==EmployeePayroll.TYPE_LOAN)"PRÉSTAMO" else "CONSUMO")+" · "+(e.reason.ifBlank{e.description})+" · "+EmployeePayroll.money(e.amountCents)+"\n"+EmployeePayroll.entryStateText(e)))}
   val pendingToPay=pendingPayrolls.firstOrNull()
   val payPeriodText=if(pendingToPay!=null)"\nPeriodo: "+pendingToPay.periodKey+"\nTotal: "+EmployeePayroll.money(pendingToPay.breakdown.netCents) else ""
   // El botón solo sale cuando hay una nómina pendiente de pago: sin
   // pendiente no se puede liquidar la semana en curso por error.
   if(pendingToPay!=null){
    root.addView(payButton("CONFIRMAR PAGO Y CERRAR PERIODO"){AlertDialog.Builder(this).setTitle("CONFIRMAR PAGO").setMessage("¿Ya se pagó a "+profile.name+"?"+payPeriodText+"\nSe marcarán como liquidados los consumos y préstamos autorizados de este periodo. Los préstamos y consumos en espera no se liquidan.").setPositiveButton("SÍ, YA SE PAGÓ"){_,_->val settleTs=pendingToPay.settleTs;val paid=EmployeePayroll.settlePayroll(this,selectedId,settleTs);if(paid!=null){val period=EmployeePayroll.payrollWeekEndKey(settleTs,cfg.payDay);SeneSync.emitPayroll(this,selectedId,period,paid.netCents);Toast.makeText(this,"Periodo liquidado.",Toast.LENGTH_LONG).show()}}.setNegativeButton("CANCELAR",null).show()})
   }
   }
  }
 }
}
