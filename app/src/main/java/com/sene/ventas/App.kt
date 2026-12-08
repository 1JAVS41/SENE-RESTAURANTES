package com.sene.ventas
import android.app.*
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.provider.Settings
import android.content.*
import android.graphics.Typeface
import android.graphics.Bitmap
import android.graphics.Rect
import android.widget.ImageView
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.net.Uri
import android.provider.DocumentsContract
import android.os.*
import android.view.Gravity
import android.view.WindowManager
import android.widget.*
import androidx.core.content.FileProvider
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.zxing.integration.android.IntentIntegrator
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import android.media.AudioManager
import android.media.ToneGenerator
import android.content.pm.PackageManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.*
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.security.KeyStore
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties

private const val GREEN=0xFF168B45.toInt()
internal const val GREEN_MAIN=0xFF00A651.toInt()
internal const val GREEN_DARK=0xFF145A43.toInt()
internal const val GREEN_MID=0xFF237A55.toInt()
internal const val SENE_BG=0xFFF4F7F4.toInt()
internal const val SENE_TINT=0xFFDDF4E5.toInt()
internal const val SENE_BORDER=0xFFD5E5DA.toInt()
internal const val SENE_TEXT=0xFF1C2B23.toInt()
internal const val SENE_MUTED=0xFF64748B.toInt()
private const val DEFAULT_PIN="2910"
private const val PATRON_PREFS="sene_patron_security"
private fun currentPatronPin(c:Context)=c.getSharedPreferences(PATRON_PREFS,Context.MODE_PRIVATE).getString("pin",DEFAULT_PIN)?:DEFAULT_PIN
private fun configuredWorkHours(c:Context)=c.getSharedPreferences(PATRON_PREFS,Context.MODE_PRIVATE).getInt("work_hours",8).coerceIn(1,24)
private fun stamp()=SimpleDateFormat("dd/MM/yyyy HH:mm:ss",Locale("es","MX")).format(Date())
internal fun parseAmount(raw:String):Double? {
 val value=raw.trim().replace("$","").replace(" ","").replace("\u00A0","")
 if(value.isEmpty())return null
 val comma=value.lastIndexOf(',');val dot=value.lastIndexOf('.')
 // F-01: más de 2 decimales tras el separador se rechaza (nulo) en vez
 // de convertir en silencio: "100,500" no puede volverse $100,500.00.
 val normalized=when{
  comma>=0&&dot>=0&&comma>dot->{if(value.length-comma-1>2)return null;value.replace(".","").replace(',','.')}
  comma>=0&&dot>=0->{if(value.length-dot-1>2)return null;value.replace(",","")}
  comma>=0->{if(value.length-comma-1>2)return null;value.replace(',','.')}
  dot>=0->{if(value.length-dot-1>2)return null;value}
  else->value
 }
 return normalized.toDoubleOrNull()
}
// F-11: el total de una venta se suma en centavos enteros (cada línea se
// redondea a centavos y se suma en Long) para no perder ni un centavo por
// el redondeo del Double. 3×$12.50=$37.50 exacto.
internal fun ticketTotalCents(items:List<Pair<Double,Int>>):Long{var total=0L;for((price,quantity) in items)total+=Store.moneyToCents(price*quantity);return total}
private fun internetTimeMillis():Long?{
 val endpoints=listOf(
  "https://worldtimeapi.org/api/timezone/America/Mexico_City",
  "https://www.google.com/generate_204",
  "https://www.cloudflare.com/"
 )
 for(endpoint in endpoints){
  var connection:HttpURLConnection?=null
  try{
   connection=(URL(endpoint).openConnection() as HttpURLConnection).apply{connectTimeout=5000;readTimeout=5000;requestMethod="GET";useCaches=false}
   connection.connect()
   if(endpoint.contains("worldtimeapi.org")){
    val body=connection.inputStream.bufferedReader().use{it.readText()}
    val unix=JSONObject(body).optLong("unixtime",0L)
    if(unix>0L)return unix*1000L
   }
   val serverDate=connection.getHeaderFieldDate("Date",0L)
   if(serverDate>0L)return serverDate
  }catch(_:Exception){}finally{connection?.disconnect()}
 }
 return null
}
private fun day()=SimpleDateFormat("dd/MM/yyyy",Locale("es","MX")).format(Date())
private fun Activity.dp(n:Int)=(n*resources.displayMetrics.density).toInt()
private fun Activity.rounded(color:Int,radius:Int=18,stroke:Int=0)=GradientDrawable().apply{setColor(color);cornerRadius=dp(radius).toFloat();if(stroke!=0)setStroke(dp(1),stroke)}
private fun Activity.page(title:String,logoAction:(()->Unit)?=null):LinearLayout {
 val v=LinearLayout(this).apply {
  orientation=LinearLayout.VERTICAL
  setPadding(dp(18),dp(18),dp(18),dp(30))
  setBackgroundColor(SENE_BG)
 }
 val top=LinearLayout(this).apply{
  orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
  setPadding(dp(16),dp(16),dp(16),dp(16))
  background=rounded(0xFFFFFFFF.toInt(),22,SENE_BORDER)
  elevation=dp(4).toFloat()
 }
 val logoFrame=FrameLayout(this).apply{background=rounded(SENE_TINT,17);setPadding(dp(6),dp(6),dp(6),dp(6))}
 val logo=ImageView(this).apply{setImageResource(R.drawable.logo_sene_pv);adjustViewBounds=true;scaleType=ImageView.ScaleType.FIT_CENTER}
 logoFrame.addView(logo,FrameLayout.LayoutParams(-1,-1,Gravity.CENTER))
 if(logoAction!=null){logoFrame.isClickable=true;logoFrame.isFocusable=true;logoFrame.setOnClickListener{logoAction()};logoFrame.contentDescription="Abrir menú SENE"}
 top.addView(logoFrame,LinearLayout.LayoutParams(dp(58),dp(58)))
 val brandColumn=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(13),0,0,0)}
 brandColumn.addView(TextView(this).apply{text="SENE / VENTAS";textSize=20f;letterSpacing=.07f;setTextColor(SENE_TEXT);typeface=Typeface.create("sans-serif",Typeface.BOLD)})
 brandColumn.addView(TextView(this).apply{text="GESTIÓN INTELIGENTE";textSize=10f;letterSpacing=.16f;setTextColor(GREEN_DARK);setPadding(0,dp(5),0,0)})
 top.addView(brandColumn,LinearLayout.LayoutParams(0,-2,1f))
 v.addView(top,LinearLayout.LayoutParams(-1,-2))
 val accent=View(this).apply{background=rounded(0xFFFFB547.toInt(),3)}
 val accentParams=LinearLayout.LayoutParams(dp(42),dp(5));accentParams.topMargin=dp(23);accentParams.bottomMargin=dp(10);v.addView(accent,accentParams)
 v.addView(TextView(this).apply{text=title;textSize=27f;setTextColor(SENE_TEXT);typeface=Typeface.create("sans-serif",Typeface.BOLD);setPadding(0,0,0,dp(3))})
 v.addView(TextView(this).apply{text="Todo bajo control.";textSize=13f;setTextColor(SENE_MUTED);setPadding(0,0,0,dp(17))})
 return v
}
private fun Activity.txt(s:String,size:Float=17f)=TextView(this).apply{
 text=s;textSize=size;setTextColor(if(size>=17f)SENE_TEXT else SENE_MUTED)
 typeface=Typeface.create(if(size>=17f)"sans-serif-medium" else "sans-serif",Typeface.NORMAL)
 setPadding(dp(15),dp(13),dp(15),dp(13));background=rounded(0xFFFFFFFF.toInt(),14,SENE_BORDER)
 setLineSpacing(dp(2).toFloat(),1f)
 val p=LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(5);p.bottomMargin=dp(5);layoutParams=p
}
private fun Activity.input(h:String,num:Boolean=false)=EditText(this).apply{
 hint=h;textSize=16f;setSingleLine(true);imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_NEXT
 setTextColor(SENE_TEXT);setHintTextColor(0xFF929BB0.toInt())
 setPadding(dp(17),dp(15),dp(17),dp(15));background=rounded(0xFFFFFFFF.toInt(),14,SENE_BORDER)
 if(num)inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
 val p=LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(7);p.bottomMargin=dp(9);layoutParams=p
 setOnFocusChangeListener{view,hasFocus->if(hasFocus)view.postDelayed({var parent:android.view.ViewParent?=view.parent;while(parent!=null && parent !is ScrollView)parent=parent.parent;if(parent is ScrollView){val rect=Rect(0,0,view.width,view.height);parent.offsetDescendantRectToMyCoords(view,rect);val bottom=parent.height-parent.paddingBottom-dp(20);val delta=when{rect.bottom>bottom->rect.bottom-bottom+dp(28);rect.top<parent.scrollY+dp(12)->rect.top-parent.scrollY-dp(12);else->0};if(delta!=0)parent.smoothScrollBy(0,delta)}},250)}
}
private fun Activity.button(s:String,green:Boolean=true,f:()->Unit)=Button(this).apply{
 text=s;textSize=15f;typeface=Typeface.create("sans-serif",Typeface.BOLD);isAllCaps=false;letterSpacing=.025f
 minHeight=dp(54);setPadding(dp(18),dp(12),dp(18),dp(12));setTextColor(if(green)-1 else SENE_TEXT)
 background=if(green)rounded(GREEN_MAIN,14) else rounded(0xFFFFFFFF.toInt(),14,SENE_BORDER)
 elevation=dp(if(green)3 else 0).toFloat()
 val p=LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(7);p.bottomMargin=dp(7);layoutParams=p
 setOnClickListener{f()}
}
private fun Activity.powerButton(s:String,f:()->Unit)=Button(this).apply{
 text=s;textSize=16f;typeface=Typeface.create("sans-serif-black",Typeface.BOLD);isAllCaps=false;letterSpacing=.035f
 minHeight=dp(68);setPadding(dp(18),dp(14),dp(18),dp(14));setTextColor(0xFFFFFFFF.toInt())
 background=android.graphics.drawable.LayerDrawable(arrayOf(
  GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(0xFF07152F.toInt(),0xFF07152F.toInt())).apply{cornerRadius=dp(18).toFloat()},
  GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(0xFFFFD66B.toInt(),0xFFFF9D24.toInt(),0xFFB94D13.toInt())).apply{cornerRadius=dp(16).toFloat()}
 )).apply{setLayerInset(1,dp(2),dp(1),dp(2),dp(6))}
 elevation=dp(10).toFloat()
 setShadowLayer(dp(2).toFloat(),0f,dp(3).toFloat(),0xFF152443.toInt())
 val p=LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(10);p.bottomMargin=dp(10);layoutParams=p
 setOnClickListener{f()}
}
private fun Activity.display(v:LinearLayout){
 // El teclado se gestiona con WindowInsets (Android 15/16 edge-to-edge) y cada campo enfocado se desplaza por encima del IME.
 WindowCompat.setDecorFitsSystemWindows(window,false)
 window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
 val sc=ScrollView(this)
 sc.setBackgroundColor(SENE_BG)
 sc.isFillViewport=true
 sc.isSmoothScrollingEnabled=true
 sc.isVerticalScrollBarEnabled=true
 sc.clipToPadding=false
 sc.descendantFocusability=ViewGroup.FOCUS_AFTER_DESCENDANTS
 sc.addView(v)
 setContentView(sc)
 fun revealFocused(){
  val focused=currentFocus ?: return
  if(focused===sc || !focused.isShown)return
  val rect=Rect(0,0,focused.width,focused.height)
  sc.offsetDescendantRectToMyCoords(focused,rect)
  val visibleTop=sc.scrollY+sc.paddingTop+dp(10)
  val visibleBottom=sc.scrollY+sc.height-sc.paddingBottom-dp(24)
  val delta=when{
   rect.bottom>visibleBottom->rect.bottom-visibleBottom+dp(28)
   rect.top<visibleTop->rect.top-visibleTop-dp(12)
   else->0
  }
  if(delta!=0)sc.scrollBy(0,delta)
 }
 ViewCompat.setOnApplyWindowInsetsListener(sc){view,insets->
  val bars=insets.getInsets(WindowInsetsCompat.Type.systemBars())
  val ime=insets.getInsets(WindowInsetsCompat.Type.ime())
  val keyboard=insets.isVisible(WindowInsetsCompat.Type.ime())
  sc.setPadding(dp(18),bars.top+dp(12),dp(18),(if(keyboard)ime.bottom else bars.bottom)+dp(28))
  sc.post{revealFocused()}
  insets
 }
 ViewCompat.requestApplyInsets(sc)
 sc.viewTreeObserver.addOnGlobalLayoutListener{sc.post{revealFocused()}}
}
private fun Activity.msg(s:String)=Toast.makeText(this,s,Toast.LENGTH_LONG).show()
private fun Activity.forceDefaultPinChange(onSaved:()->Unit){
 val next=input("Crea tu nuevo PIN privado",true).apply{inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD}
 val confirm=input("Confirma tu nuevo PIN",true).apply{inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD}
 val box=LinearLayout(this).apply{orientation=1;setPadding(dp(18),dp(8),dp(18),dp(8));addView(next);addView(confirm)}
 val dialog=AlertDialog.Builder(this)
  .setTitle("🚨🚨 ALERTA CRÍTICA DE SEGURIDAD 🚨🚨")
  .setMessage("ATENCIÓN: ESTÁS UTILIZANDO EL PIN DE FÁBRICA 2910. CUALQUIER PERSONA QUE LO CONOZCA PODRÍA ENTRAR A SOY PATRÓN Y ACCEDER A LA ADMINISTRACIÓN DEL NEGOCIO. DEBES REEMPLAZARLO AHORA POR UN PIN NUEVO, PRIVADO Y QUE SOLO TÚ, COMO DUEÑO, DEBES CONOCER. NO LO COMPARTAS NI LO ANOTES A LA VISTA.\n\nPor seguridad, no podrás continuar hasta crear y confirmar tu nuevo PIN.")
  .setView(box).setCancelable(false).setPositiveButton("CAMBIAR PIN AHORA",null).create()
 dialog.setOnShowListener{
  dialog.setCanceledOnTouchOutside(false)
  dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
   val a=next.text.toString();val b=confirm.text.toString()
   if(a.length<4||a.length>12||a.any{!it.isDigit()}){next.error="Usa de 4 a 12 dígitos";return@setOnClickListener}
   if(a==DEFAULT_PIN){next.error="No puedes conservar el PIN predeterminado 2910";return@setOnClickListener}
   if(a!=b){confirm.error="Los PIN no coinciden";return@setOnClickListener}
   val saved=getSharedPreferences(PATRON_PREFS,Context.MODE_PRIVATE).edit()
    .putString("pin",a).putBoolean("default_pin_warning_shown",true).commit()
   if(!saved){msg("No se pudo guardar el nuevo PIN. Inténtalo nuevamente.");return@setOnClickListener}
   dialog.dismiss()
   AlertDialog.Builder(this).setTitle("PIN actualizado")
    .setMessage("Tu PIN nuevo quedó guardado en este dispositivo. Solo tú debes conocerlo. El aviso del PIN predeterminado no volverá a aparecer.")
    .setPositiveButton("CONTINUAR"){_,_->onSaved()}.setCancelable(false).show()
  }
 }
 dialog.show()
}
private fun Activity.pin(ok:()->Unit){
 val prefs=getSharedPreferences(PATRON_PREFS,Context.MODE_PRIVATE)
 val biometricEnabled=prefs.getBoolean("biometric_enabled",false)
 val e=input("PIN del patrón",true).apply{inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD}
 val dialog=AlertDialog.Builder(this).setTitle("Soy Patrón").setMessage(if(biometricEnabled)"Puedes entrar con tu huella o con tu PIN." else "Introduce tu PIN para continuar.").setView(e)
  .setPositiveButton("ENTRAR",null).setNegativeButton("CANCELAR",null)
  .setNeutralButton(if(biometricEnabled)"USAR HUELLA" else "CERRAR",null).setCancelable(false).create()
 dialog.setOnShowListener{
  dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{dialog.dismiss();finish()}
  dialog.setOnCancelListener{finish()}
  dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
   if(e.text.toString()==currentPatronPin(this)){dialog.dismiss();if(currentPatronPin(this)==DEFAULT_PIN)forceDefaultPinChange{ok()}else ok()}else{e.text?.clear();e.error="PIN incorrecto"}
  }
  dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener{
   if(!biometricEnabled){dialog.dismiss();finish();return@setOnClickListener}
   val host=this
   if(host !is FragmentActivity){msg("La autenticación biométrica no está disponible en esta pantalla");return@setOnClickListener}
   val manager=BiometricManager.from(host)
   if(manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)!=BiometricManager.BIOMETRIC_SUCCESS){msg("La huella no está disponible. Puedes entrar con tu PIN.");return@setOnClickListener}
   val prompt=BiometricPrompt(host,ContextCompat.getMainExecutor(host),object:BiometricPrompt.AuthenticationCallback(){
    override fun onAuthenticationSucceeded(result:BiometricPrompt.AuthenticationResult){dialog.dismiss();if(currentPatronPin(host)==DEFAULT_PIN)forceDefaultPinChange{ok()}else ok()}
    override fun onAuthenticationError(errorCode:Int,errString:CharSequence){msg("No se pudo autenticar. Puedes usar tu PIN.")}
    override fun onAuthenticationFailed(){msg("Huella no reconocida. Intenta de nuevo o usa tu PIN.")}
   })
   val info=BiometricPrompt.PromptInfo.Builder().setTitle("Entrar a Soy Patrón").setSubtitle("Confirma tu identidad con la huella").setNegativeButtonText("CANCELAR").build()
   prompt.authenticate(info)
  }
 }
 dialog.show()
}
private object InventoryCrypto {
 private const val ALIAS="SENE_INVENTORY_AES_KEY"
 private val MAGIC="SENEENC1".toByteArray(Charsets.US_ASCII)
 private const val IV_SIZE=12
 private fun key():SecretKey {
  val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
  val existing=ks.getKey(ALIAS,null) as? SecretKey
  if(existing!=null)return existing
  val generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore")
  generator.init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
   .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
   .setRandomizedEncryptionRequired(true).build())
  return generator.generateKey()
 }
 fun encrypt(plain:ByteArray):ByteArray {
  val cipher=Cipher.getInstance("AES/GCM/NoPadding")
  cipher.init(Cipher.ENCRYPT_MODE,key())
  val iv=cipher.iv
  return MAGIC+iv+cipher.doFinal(plain)
 }
 fun isEncrypted(data:ByteArray)=data.size>=MAGIC.size+IV_SIZE+16 && data.copyOfRange(0,MAGIC.size).contentEquals(MAGIC)
 fun decrypt(data:ByteArray):ByteArray {
  if(!isEncrypted(data))throw java.io.IOException("El archivo no tiene el formato cifrado de SENE-VENTAS")
  val iv=data.copyOfRange(MAGIC.size,MAGIC.size+IV_SIZE)
  val cipher=Cipher.getInstance("AES/GCM/NoPadding")
  cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,iv))
  return cipher.doFinal(data.copyOfRange(MAGIC.size+IV_SIZE,data.size))
 }
}
private object InventoryArchive {
 private fun nextNumber(activity:Activity,tree:Uri?=null,employeeId:String?=null,workerName:String=""):Long {
  var highest=0L
  val local=if(!employeeId.isNullOrBlank())WorkerArchive.localInventoryFolder(activity,employeeId,workerName) else java.io.File(activity.getExternalFilesDir(null)?:activity.filesDir,"INVENTARIO-SENE")
  local.list()?.forEach{name->val n=Regex("(?i)^inventario-(\\d+)\\.txt$").matchEntire(name)?.groupValues?.get(1)?.toLongOrNull()?:0L;if(n>highest)highest=n}
  if(tree!=null)try{
   InventoryReader.listSnapshots(activity,tree).filter{snap->
    if(employeeId.isNullOrBlank()) !snap.folder.contains("/ TRABAJADORES /") && !snap.folder.contains("TRABAJADORES /")
    else snap.folder.contains(WorkerArchive.profileKey(employeeId,workerName),true)
   }.forEach{snap->val n=Regex("(?i)^inventario-(\\d+)\\.txt$").matchEntire(snap.file)?.groupValues?.get(1)?.toLongOrNull()?:0L;if(n>highest)highest=n}
  }catch(_:Exception){}
  return highest+1L
 }
 fun saveLocal(activity:Activity,products:JSONArray,employeeId:String?=null,workerName:String=""):java.io.File {
  val folder=if(!employeeId.isNullOrBlank())WorkerArchive.localInventoryFolder(activity,employeeId,workerName) else java.io.File(activity.getExternalFilesDir(null)?:activity.filesDir,"INVENTARIO-SENE")
  if(!folder.exists()&&!folder.mkdirs())throw java.io.IOException("No se pudo crear la carpeta local de inventarios")
  val savedTree=activity.getSharedPreferences("sene_ventas_local",0).getString("report_tree_uri",null)?.let{Uri.parse(it)}
  val number=nextNumber(activity,savedTree,employeeId,workerName)
  val target=java.io.File(folder,"inventario-$number.txt")
  writeInventory(target.outputStream(),products)
  if(!target.exists()||target.length()==0L)throw java.io.IOException("No se pudo verificar el inventario local")
  if(employeeId.isNullOrBlank())activity.getSharedPreferences("sene_ventas_local",0).edit().putBoolean("first_inventory_created",true).putString("inventory_source_file",target.name).putString("inventory_source_updated",stamp()).apply()
  return target
 }
 private fun writeInventory(stream:java.io.OutputStream,products:JSONArray){
  val out=StringBuilder("INVENTARIO_SENE_V1\nActualizado: ").append(stamp()).append("\nCódigo | Producto | Precio | Existencia | Pasillo | Estante | Categoría")
  // F-33: el precio en el TXT lleva $ y 2 decimales (Store.money), igual que el reporte de turno.
  for(i in 0 until products.length()){val p=products.optJSONObject(i)?:continue;out.append("\n").append(p.optString("code")).append(" | ").append(p.optString("name")).append(" | ").append(Store.money(p.optDouble("price"))).append(" | ").append(p.optInt("stock")).append(" | ").append(p.optString("aisle")).append(" | ").append(p.optString("shelf")).append(" | ").append(p.optString("category"))}
  stream.use{it.write(out.toString().toByteArray(Charsets.UTF_8))}
 }
 fun save(activity:Activity,products:JSONArray,employeeId:String?=null,workerName:String=""):Boolean {
  val local=saveLocal(activity,products,employeeId,workerName)
  val saved=activity.getSharedPreferences("sene_ventas_local",0).getString("report_tree_uri",null)?:return false
  return try{
   val tree=Uri.parse(saved);val resolver=activity.contentResolver
   val folder=if(!employeeId.isNullOrBlank())WorkerArchive.profileSection(activity,tree,employeeId,workerName,"INVENTARIOS") else {
    val root=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree))
    val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getDocumentId(root))
    var found:Uri?=null
    resolver.query(children,arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME),null,null,null)?.use{cur->
     val id=cur.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);val col=cur.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
     while(cur.moveToNext())if(id>=0&&col>=0&&cur.getString(col)=="INVENTARIO-SENE")found=DocumentsContract.buildDocumentUriUsingTree(tree,cur.getString(id))
    }
    found?:DocumentsContract.createDocument(resolver,root,DocumentsContract.Document.MIME_TYPE_DIR,"INVENTARIO-SENE")?:throw java.io.IOException("No se pudo crear INVENTARIO-SENE")
   }
   val number=Regex("(?i)^inventario-(\\d+)\\.txt$").matchEntire(local.name)?.groupValues?.get(1)?:throw java.io.IOException("Número de inventario inválido")
   val name="inventario-$number.txt"
   val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getDocumentId(folder))
   var target:Uri?=null
   resolver.query(children,arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME),null,null,null)?.use{cur->
    val id=cur.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);val col=cur.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
    while(cur.moveToNext())if(id>=0&&col>=0&&cur.getString(col)==name)target=DocumentsContract.buildDocumentUriUsingTree(tree,cur.getString(id))
   }
   val file=target?:DocumentsContract.createDocument(resolver,folder,"text/plain",name)?:throw java.io.IOException("No se pudo crear $name")
   resolver.openOutputStream(file,"w")?.use{out->local.inputStream().use{it.copyTo(out)}}?:throw java.io.IOException("No se pudo escribir $name")
   true
  }catch(_:Exception){false}
 }
}
private data class InventorySnapshot(val folder:String,val file:String,val updated:String,val products:JSONArray)
private object InventoryReader {
 fun readSnapshot(activity:Activity,uri:Uri,fileName:String?=null,folderName:String=""):InventorySnapshot {
  val resolver=activity.contentResolver
  val name=fileName?:run{
   var value=uri.lastPathSegment?: "inventario.txt"
   resolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use{cur->if(cur.moveToFirst()){val col=cur.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);if(col>=0)value=cur.getString(col)?:value}}
   value
  }
  val raw=resolver.openInputStream(uri)?.use{it.readBytes()}?:throw java.io.IOException("No se pudo abrir el archivo seleccionado")
  val decoded=if(InventoryCrypto.isEncrypted(raw))InventoryCrypto.decrypt(raw) else raw
  // Compatibilidad con TXT de inventarios creados por versiones anteriores.
  // No se exige una frase fija en el encabezado; se valida la tabla real.
  val content=when {
   decoded.size>=2 && decoded[0]==0xFF.toByte() && decoded[1]==0xFE.toByte() -> String(decoded,2,decoded.size-2,Charsets.UTF_16LE)
   decoded.size>=2 && decoded[0]==0xFE.toByte() && decoded[1]==0xFF.toByte() -> String(decoded,2,decoded.size-2,Charsets.UTF_16BE)
   else -> String(decoded,Charsets.UTF_8).removePrefix("\uFEFF")
  }.replace("\u0000","").replace("\r\n","\n").replace("\r","\n")
  val lines=content.lineSequence().map{it.trim().trim('\uFEFF')}.filter{it.isNotBlank()}.toList()
  val markerIndex=lines.indexOfFirst{it.equals("INVENTARIO_SENE_V1",true)}
  val products=JSONArray()
  val dataLines=if(markerIndex>=0)lines.drop(markerIndex+1) else lines
  for(line in dataLines){
   val header=java.text.Normalizer.normalize(line,java.text.Normalizer.Form.NFD)
    .replace(Regex("\\p{Mn}+"),"").lowercase(Locale.ROOT)
   if(line.startsWith("Actualizado:",true) || (header.contains("codigo") && header.contains("producto")) || header.startsWith("sene ventas") || header.startsWith("inventario"))continue
      val parts=when{
    line.contains("|")->line.split("|").map{it.trim()}
    line.contains("\t")->line.split("\t").map{it.trim()}
    line.contains(";")->line.split(";").map{it.trim()}
    else->emptyList()
   }
   if(parts.size<4)continue
   val priceText=parts[2].replace("$","").replace(" ","")
   val normalizedPrice=if(priceText.contains(".")&&priceText.contains(","))priceText.replace(",","") else priceText.replace(",",".")
   val price=parseAmount(parts[2])
   val stock=Regex("-?\\d+").find(parts[3])?.value?.toIntOrNull()
   if(parts[0].isNotBlank()&&parts[1].isNotBlank()&&price!=null&&stock!=null){
    products.put(JSONObject().put("code",parts[0]).put("name",parts[1]).put("price",price).put("stock",stock).put("aisle",parts.getOrElse(4){""}).put("shelf",parts.getOrElse(5){""}).put("category",parts.getOrElse(6){""}))
   }
  }
  if(products.length()==0)throw java.io.IOException("El TXT se reconoció como inventario SENE, pero no se encontraron filas válidas. Se esperaba: Código | Producto | Precio | Existencia")
  val updated=content.lineSequence().firstOrNull{it.startsWith("Actualizado: ")}?.removePrefix("Actualizado: ")?:folderName.ifBlank{"Fecha no indicada"}
  return InventorySnapshot(folderName,name,updated,products)
 }
 fun listSnapshots(activity:Activity,tree:Uri):List<InventorySnapshot> {
  val resolver=activity.contentResolver
  val rootId=DocumentsContract.getTreeDocumentId(tree)
  val root=DocumentsContract.buildDocumentUriUsingTree(tree,rootId)
  val candidates=mutableListOf<Triple<String,String,Uri>>()
  val visited=mutableSetOf<String>()
  fun collect(parent:Uri,label:String,depth:Int){
   if(depth>8)return
   val parentId=DocumentsContract.getDocumentId(parent)
   if(!visited.add(parentId))return
   val child=DocumentsContract.buildChildDocumentsUriUsingTree(tree,parentId)
   resolver.query(child,arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE),null,null,null)?.use{cur->
    val id=cur.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);val name=cur.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);val mime=cur.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
    while(cur.moveToNext()){
     if(id<0||name<0||mime<0)continue
     val childName=cur.getString(name)?:continue
     val childId=cur.getString(id)
     val childUri=DocumentsContract.buildDocumentUriUsingTree(tree,childId)
     if(cur.getString(mime)==DocumentsContract.Document.MIME_TYPE_DIR){
      collect(childUri,if(label.isBlank())childName else "$label / $childName",depth+1)
     }else if(childName.endsWith(".txt",true)||childName.endsWith(".sene",true)){
      candidates.add(Triple(label.ifBlank{"INVENTARIO SENE"},childName,childUri))
     }
    }
   }
  }
  collect(root,"",0)
  val snapshots=mutableListOf<InventorySnapshot>()
  for(item in candidates.sortedByDescending{it.second})try{snapshots.add(readSnapshot(activity,item.third,item.second,item.first))}catch(_:Exception){}
  return snapshots
 }
 fun latest(activity:Activity,tree:Uri):InventorySnapshot {
  val snapshots=listSnapshots(activity,tree)
  val formatter=SimpleDateFormat("dd/MM/yyyy HH:mm:ss",Locale("es","MX"))
  return snapshots.maxWithOrNull(compareBy<InventorySnapshot>{Regex("(?i)^inventario-(\\d+)\\.txt$").matchEntire(it.file)?.groupValues?.get(1)?.toLongOrNull()?:0L}.thenBy{snapshot->try{formatter.parse(snapshot.updated)?.time?:0L}catch(_:Exception){0L}})
   ?:throw java.io.IOException("No se encontró un inventario válido en INVENTARIO SENE")
 }
 fun latestMaster(activity:Activity,tree:Uri?):InventorySnapshot? {
  val candidates=mutableListOf<InventorySnapshot>()
  val local=java.io.File(activity.getExternalFilesDir(null)?:activity.filesDir,"INVENTARIO-SENE")
  local.listFiles()?.filter{it.isFile&&it.name.matches(Regex("(?i)^inventario-\\d+\\.txt$"))}?.forEach{file->
   try{
    val content=file.readText(Charsets.UTF_8);val products=JSONArray()
    content.lineSequence().map{it.trim()}.filter{it.isNotBlank()}.forEach{line->
     if(line.startsWith("Actualizado:",true)||line.startsWith("Código",true)||line.equals("INVENTARIO_SENE_V1",true))return@forEach
     val parts=line.split("|").map{it.trim()};if(parts.size<4)return@forEach
     val price=parseAmount(parts[2]);val stock=Regex("-?\\d+").find(parts[3])?.value?.toIntOrNull()
     if(parts[0].isNotBlank()&&parts[1].isNotBlank()&&price!=null&&stock!=null)products.put(JSONObject().put("code",parts[0]).put("name",parts[1]).put("price",price).put("stock",stock).put("aisle",parts.getOrElse(4){""}).put("shelf",parts.getOrElse(5){""}).put("category",parts.getOrElse(6){""}))
    }
    if(products.length()>0){val updated=content.lineSequence().firstOrNull{it.startsWith("Actualizado: ")}?.removePrefix("Actualizado: ")?: "Fecha no indicada";candidates.add(InventorySnapshot("INVENTARIO-SENE",file.name,updated,products))}
   }catch(_:Exception){}
  }
  if(tree!=null)try{candidates.addAll(listSnapshots(activity,tree).filter{!it.folder.contains("TRABAJADORES",true)&&it.file.matches(Regex("(?i)^inventario-\\d+\\.txt$"))})}catch(_:Exception){}
  return candidates.maxWithOrNull(compareBy<InventorySnapshot>{Regex("(?i)^inventario-(\\d+)\\.txt$").matchEntire(it.file)?.groupValues?.get(1)?.toLongOrNull()?:0L}.thenBy{it.updated})
 }
 fun latestForWorker(activity:Activity,tree:Uri?,employeeId:String,workerName:String):InventorySnapshot? {
  val key=WorkerArchive.profileKey(employeeId,workerName)
  val candidates=mutableListOf<InventorySnapshot>()
  val local=WorkerArchive.localInventoryFolder(activity,employeeId,workerName)
  local.listFiles()?.filter{it.isFile&&it.name.matches(Regex("(?i)^inventario-\\d+\\.txt$"))}?.forEach{file->
   try{
    val content=file.readText(Charsets.UTF_8)
    val products=JSONArray()
    content.lineSequence().map{it.trim()}.filter{it.isNotBlank()}.forEach{line->
     if(line.startsWith("Actualizado:",true)||line.startsWith("Código",true)||line.equals("INVENTARIO_SENE_V1",true))return@forEach
     val parts=line.split("|").map{it.trim()};if(parts.size<4)return@forEach
     val price=parseAmount(parts[2]);val stock=Regex("-?\\d+").find(parts[3])?.value?.toIntOrNull()
     if(parts[0].isNotBlank()&&parts[1].isNotBlank()&&price!=null&&stock!=null)products.put(JSONObject().put("code",parts[0]).put("name",parts[1]).put("price",price).put("stock",stock).put("aisle",parts.getOrElse(4){""}).put("shelf",parts.getOrElse(5){""}).put("category",parts.getOrElse(6){""}))
    }
    if(products.length()>0){val updated=content.lineSequence().firstOrNull{it.startsWith("Actualizado: ")}?.removePrefix("Actualizado: ")?: "Fecha no indicada";candidates.add(InventorySnapshot("INVENTARIO-SENE / TRABAJADORES / $key / INVENTARIOS",file.name,updated,products))}
   }catch(_:Exception){}
  }
  if(tree!=null)try{candidates.addAll(listSnapshots(activity,tree).filter{it.folder.contains(key,true)})}catch(_:Exception){}
  return candidates.maxWithOrNull(compareBy<InventorySnapshot>{Regex("(?i)^inventario-(\\d+)\\.txt$").matchEntire(it.file)?.groupValues?.get(1)?.toLongOrNull()?:0L}.thenBy{it.updated})
 }

}
private fun whatsapp(a:Activity,body:String,after:()->Unit={}){val u="https://wa.me/"+Store.phone(a)+"?text="+URLEncoder.encode(body,"UTF-8");try{a.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(u)));after()}catch(e:Exception){a.msg("No se pudo abrir WhatsApp")}}

class InicioTurnoActivity:FragmentActivity(){
 private var internet="Consultando internet…"
 private lateinit var internetLabel:TextView
 private var internetBaseMillis=0L
 private var internetBaseElapsed=0L
 private val internetClockHandler=Handler(Looper.getMainLooper())
 private val internetClockTick=object:Runnable{override fun run(){
  if(internetBaseMillis>0L){
   val current=internetBaseMillis+(SystemClock.elapsedRealtime()-internetBaseElapsed)
   val formatted=SimpleDateFormat("dd/MM/yyyy HH:mm:ss",Locale("es","MX")).format(Date(current))
   val difference=Math.abs(current-System.currentTimeMillis())
   val status=if(difference>60000L)"\n⚠ La hora del celular difiere por más de 1 minuto." else "\n✓ Hora del celular sincronizada."
   internet="Internet: $formatted$status"
   if(::internetLabel.isInitialized)internetLabel.text=internet
  }
  internetClockHandler.postDelayed(this,1000L)
 }}
 private var shiftStartReady=false
 private var refreshAfterPatron=false
 override fun onResume(){super.onResume();if(::internetLabel.isInitialized)enforceLicenseGate(this){};if(shiftStartReady){shiftStartReady=false;startActivity(Intent(this,MainActivity::class.java));finish()}else if(refreshAfterPatron){refreshAfterPatron=false;draw()}}
 override fun onCreate(b:Bundle?){super.onCreate(b);Protection.requireActivation(this){continueAfterAuthorization()}}
 private fun continueAfterAuthorization(){enforceLicenseGate(this){if(Store.shift(this)!=null){startActivity(Intent(this,MainActivity::class.java));finish();return@enforceLicenseGate};draw();consultInternetTime()}}
 private fun consultInternetTime(){
  internet="Consultando hora de Internet…"
  if(::internetLabel.isInitialized)internetLabel.text="Internet: "+internet
  Thread{
   val onlineMillis=InternetTimeCache.currentTimeMillis(this){internetTimeMillis()}
   runOnUiThread{
    if(onlineMillis!=null){
     internetBaseMillis=onlineMillis
     internetBaseElapsed=SystemClock.elapsedRealtime()
     internetClockHandler.removeCallbacks(internetClockTick)
     internetClockTick.run()
    }else{
     internet="Sin respuesta de servidores de hora; se usa la hora del celular."
     if(::internetLabel.isInitialized)internetLabel.text="Internet: "+internet
    }
   }
  }.start()
 }

 override fun onDestroy(){internetClockHandler.removeCallbacks(internetClockTick);deviceClockHandler.removeCallbacks(deviceClockTick);super.onDestroy()}
 private var pendingWorker=""
 private var pendingWorkerPhone=""
 private var pendingWorkerId=""
 private var pendingCash=""
 private fun startShiftWithLatestInventory(workerId:String,worker:String,phone:String,cash:String){
  // La clave debe quedar configurada antes de registrar el turno o preparar reportes.
  ReportKeySetup.ensureConfigured(this){
   continueStartShiftWithLatestInventory(workerId,worker,phone,cash)
  }
 }
 private fun continueStartShiftWithLatestInventory(workerId:String,worker:String,phone:String,cash:String){
  pendingWorkerId=workerId
  val localProducts=Store.masterProducts(this)
  val saved=getSharedPreferences("sene_ventas_local",0).getString("report_tree_uri",null)
  // Cada perfil recupera su propio inventario más reciente; si aún no tiene uno,
  // el primer turno parte del inventario general existente.
  val profile=WorkerProfiles.all(this).firstOrNull{it.id==workerId}
  profile?.let{WorkerArchive.ensureProfileFolders(this,it.id,it.name)}
  val hasLocalProfileInventory=profile?.let{WorkerArchive.localInventoryFolder(this,it.id,it.name).listFiles()?.any{f->f.isFile&&f.name.matches(Regex("(?i)^inventario-\\d+\\.txt$"))}==true}==true
  if(localProducts.length()>0 || !saved.isNullOrBlank() || hasLocalProfileInventory){
   createShiftReport(workerId,worker,phone,cash,saved?.takeIf{it.isNotBlank()}?.let{Uri.parse(it)})
   return
  }
  AlertDialog.Builder(this).setTitle("PRIMER USO DE SENE-VENTAS")
   .setMessage("Es la primera vez usando SENE-VENTAS. Dirígete a la sección Soy Patrón para generar o cargar tu primer inventario.")
   .setPositiveButton("IR A SOY PATRÓN"){_,_->pin{startActivity(Intent(this,PatronActivity::class.java))}}
   .setNegativeButton("Cerrar",null).show()
 }
 private fun createShiftReport(workerId:String,worker:String,phone:String,cash:String,tree:Uri?){
  try{
   // Trabajador dado de baja (ACT=0 en el TR o BT de SeneAdmin): no se
   // crea el turno aunque se llegue hasta aquí por otro camino.
   val shiftProfile=WorkerProfiles.all(this).firstOrNull{it.id==workerId}
   if(shiftProfile!=null&&!shiftProfile.active){
    AlertDialog.Builder(this).setTitle("NO PUEDES INICIAR TURNO").setMessage("Este trabajador está dado de baja, por eso no puede iniciar turno.\n\nSi crees que hay un error, habla con tu patrón.").setPositiveButton("ENTENDIDO",null).show()
    return}
   // Vacaciones o permisos aprobados (orden del dueño 2026-12-01):
   // si hoy cae en vacaciones o un permiso aprobado, no se crea el turno.
   WorkerTimeOff.bloqueo(this,workerId,System.currentTimeMillis())?.let{bloqueo->
    AlertDialog.Builder(this).setTitle("NO PUEDES INICIAR TURNO").setMessage(WorkerTimeOffCore.mensajeBloqueo(bloqueo)+"\n\nSi crees que hay un error, habla con tu patrón.").setPositiveButton("ENTENDIDO",null).show()
    return}
   // B14: si ya hay un turno activo, no se crea otro turno ni se manda
   // otro marcaje de entrada (sin ventana de 60 segundos).
   val activeNow=Store.shift(this)
   if(activeNow!=null){msg("Ya hay un turno activo. Ciérralo antes de iniciar otro.");return}
   val localProducts=Store.masterProducts(this)
   val savedTree=tree?:getSharedPreferences("sene_ventas_local",0).getString("report_tree_uri",null)?.takeIf{it.isNotBlank()}?.let{Uri.parse(it)}
   // Un TXT cargado ya deja el inventario disponible en Store. Si no existe
   // permiso de carpeta, el respaldo se guarda en el espacio privado de SENE.
   val profileName=WorkerProfiles.all(this).firstOrNull{it.id==workerId}?.name?:worker
   val profileKey=WorkerArchive.profileKey(workerId,profileName)
   ArchiveRetention.cleanupIfDue(this,savedTree)
   // Todos los perfiles comienzan siempre desde el inventario maestro más reciente.
   // Las copias e historiales individuales permanecen dentro de su carpeta de perfil.
   val snapshot=try{InventoryReader.latestMaster(this,savedTree)}catch(_:Exception){null}
   WorkerArchive.ensureProfileFolders(this,workerId,profileName)
   val latest=snapshot?.folder?: "INVENTARIO SENE"
   val prefs=getSharedPreferences("sene_ventas_local",0)
   val newest=snapshot?.file?:prefs.getString("inventory_source_file","Inventario maestro local")!!
   val updated=snapshot?.updated?:prefs.getString("inventory_source_updated","Cargado desde inventario maestro local")!!
   val products=snapshot?.products?:localProducts
   if(products.length()==0)throw java.io.IOException("No se encontró un inventario maestro válido")
   Store.saveProducts(this,products,true)
   // M24 (auditoria 2026-12-07): verificacion real del inventario guardado
   // al abrir turno: se relee lo guardado y se compara codigo por codigo
   // con el maestro. Si no coincide se reintenta una vez; si sigue sin
   // coincidir no se abre el turno.
   fun inventorySavedOk():Boolean{val reloaded=Store.products(this);if(reloaded.length()!=products.length())return false;for(i in 0 until products.length()){val expected=products.optJSONObject(i)?:return false;val got=reloaded.optJSONObject(i)?:return false;if(got.optString("code")!=expected.optString("code")||got.optInt("stock")!=expected.optInt("stock"))return false};return true}
   if(!inventorySavedOk()){Store.saveProducts(this,products,true);if(!inventorySavedOk()){msg("No se pudo verificar el inventario guardado. No se abrió el turno. Inténtalo de nuevo.");return}}
   // Se crea una copia inicial para el perfil, sin convertirla en la fuente maestra.
   InventoryArchive.save(this,products,workerId,profileName)
   val now=System.currentTimeMillis()
   val employeeConfig=EmployeePayroll.config(this,workerId)
   val hours=employeeConfig?.dailyHours?:8
   val dayNames=listOf("","Domingo","Lunes","Martes","Miércoles","Jueves","Viernes","Sábado")
   val workDays=employeeConfig?.workDaysOfWeek?.sortedBy{if(it==Calendar.SUNDAY)0 else it}?.joinToString(", "){dayNames.getOrElse(it){"-"}}?: "Pendiente de configurar"
   val payDayName=employeeConfig?.let{dayNames.getOrElse(it.payDay){"-"}}?: "Pendiente de configurar"
   val shift=JSONObject().put("shiftId",UUID.randomUUID().toString()).put("reportCount",0).put("employeeId",workerId).put("worker",worker).put("phone",phone).put("cash",parseAmount(cash)?:0.0).put("started",stamp()).put("startTs",now).put("workHours",hours).put("expectedEndTs",now+hours*3600000L).put("expectedEnd",SimpleDateFormat("dd/MM/yyyy HH:mm:ss",Locale("es","MX")).format(Date(now+hours*3600000L))).put("lastReport",now).put("workDaysOfWeek",JSONArray().apply{employeeConfig?.workDaysOfWeek?.sorted()?.forEach{put(it)}}).put("weeklySalaryCents",employeeConfig?.weeklySalaryCents?:0L).put("payDay",employeeConfig?.payDay?:0)
   val report=StringBuilder("SENE-VENTAS - INICIO DE TURNO\nFecha y hora: ").append(stamp()).append("\nTrabajador: ").append(worker).append("\nNúmero del trabajador: ").append(phone).append("\nHoras de jornada: ").append(hours).append("\nDías laborales: ").append(workDays).append("\nSueldo semanal: ").append(employeeConfig?.let{EmployeePayroll.money(it.weeklySalaryCents)}?: "Pendiente de configurar").append("\nDía de pago: ").append(payDayName).append("\nCaja inicial: ").append(Store.money(shift.optDouble("cash"))).append("\nInventario SENE: carpeta ").append(latest).append("\nArchivo de inventario: ").append(newest).append("\nÚltima actualización del inventario: ").append(updated).append("\n\nINVENTARIO_SENE_V1\nCódigo | Producto | Precio | Existencia | Pasillo | Estante")
   for(i in 0 until products.length()){val item=products.optJSONObject(i)?:continue;report.append("\n").append(item.optString("code")).append(" | ").append(item.optString("name")).append(" | ").append(Store.money(item.optDouble("price"))).append(" | ").append(item.optInt("stock")).append(" | ").append(item.optString("aisle")).append(" | ").append(item.optString("shelf")).append(" | ").append(item.optString("category"))}
   val body=report.toString()+REPORT_BACKUP_NOTE
   if(savedTree!=null) saveTextBackup(this,savedTree,"SENE-VENTAS-INICIO",body,workerId,worker)
   else saveTextBackupLocal(this,"SENE-VENTAS-INICIO",body,workerId,worker)
   Store.saveShift(this,shift)
   SeneNotifications.scheduleShiftEnd(this,shift)
   val lateMinutes=EmployeePayroll.recordShiftStart(this,workerId,now)
   if(lateMinutes<0)msg("Aviso: no se pudo guardar el registro de asistencia local.")
   // Apertura de caja [EC] CA: se envía luego luego al iniciar el turno.
   // TAR: si llegó tarde, los minutos de retardo (0 = a tiempo).
   SeneSync.emitCashOpen(this,shift.optString("shiftId"),shift.optDouble("cash"),now,lateMinutes.coerceAtLeast(0))
   // Perfiles registrados antes del evento TR: se reenvían al iniciar el turno
   // para que viajen sin tener que guardarlos uno por uno. SeneAdmin actualiza
   // por EMP, así que repetirlo no duplica nada.
   try{WorkerProfiles.all(this).forEach{existingProfile->EmployeePayroll.config(this,existingProfile.id)?.let{existingCfg->try{SeneSync.emitWorkerProfile(this,existingProfile,existingCfg)}catch(_:Exception){}}}}catch(_:Exception){}
   // Envío automático al iniciar el turno: paquete [SYNC] con lo pendiente,
   // best-effort en segundo plano; si no hay nada pendiente no se manda nada.
   // El try/catch garantiza que un fallo del envío jamás impida iniciar el turno.
   try{
    val startSyncInstallationId=ActivationApi.installationId(this)
    val startSyncPackage=SeneSync.buildAndSavePackage(this,startSyncInstallationId)
    if(startSyncPackage!=null)SyncTransport.sendPackageBestEffort(this,startSyncPackage,startSyncInstallationId)
   }catch(_:Exception){}
   shiftStartReady=true
   msg(when{lateMinutes==1->"Turno iniciado. Llegaste 1 minuto tarde.";lateMinutes>1->"Turno iniciado. Llegaste $lateMinutes minutos tarde.";else->"Turno iniciado. Reporte guardado en el teléfono."})
   // Ir luego luego a la pantalla de trabajo: al cerrar el diálogo la
   // pantalla no vuelve a pasar por onResume, así que sin esto se quedaba
   // en INICIAR TURNO hasta minimizar la app.
   startActivity(Intent(this,MainActivity::class.java))
   finish()
  }catch(e:Exception){AlertDialog.Builder(this).setTitle("No se pudo iniciar el turno").setMessage("No se pudo guardar el respaldo en INVENTARIO SENE. Verifica que la carpeta esté disponible y tenga permisos de escritura.\n\nDetalle: "+(e.message?:"Error desconocido.")).setPositiveButton("IR A SOY PATRÓN"){_,_->pin{startActivity(Intent(this,PatronActivity::class.java))}}.setNegativeButton("Cerrar",null).show()}
 }
 override fun onActivityResult(r:Int,c:Int,d:Intent?){super.onActivityResult(r,c,d);if(r==START_INVENTORY_TREE_REQUEST&&c==RESULT_OK){val tree=d?.data?:return;try{contentResolver.takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION);getSharedPreferences("sene_ventas_local",0).edit().putString("report_tree_uri",tree.toString()).apply();WorkerProfiles.all(this).forEach{WorkerArchive.ensureProfileFolders(this,it.id,it.name)};createShiftReport(pendingWorkerId,pendingWorker,pendingWorkerPhone,pendingCash,tree)}catch(e:Exception){msg("No se pudo guardar el acceso a Inventario SENE: "+(e.message?:"error"))}}}
 private fun chooseWorker(){
  val profiles=WorkerProfiles.all(this)
  if(profiles.isEmpty()){
   AlertDialog.Builder(this).setTitle("SIN PERFILES DISPONIBLES")
    .setMessage("Solicita a tu patrón que te dé de alta en el sistema y te entregue tus datos de acceso para poder iniciar turno.")
    .setPositiveButton("ENTENDIDO",null).show()
   return
  }
  val content=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(8),dp(18),dp(8))}
  val scroll=ScrollView(this)
  lateinit var dialog:AlertDialog
  profiles.forEach{profile->
   content.addView(button("👤  "+profile.name,false){dialog.dismiss();authenticateWorker(profile)})
  }
  scroll.addView(content)
  dialog=AlertDialog.Builder(this).setTitle("INICIAR TURNO").setView(scroll)
   .setNegativeButton("CERRAR",null).create()
  dialog.show()
 }
 private fun authenticateWorker(profile:WorkerProfiles.Profile){
  // Trabajador dado de baja (ACT=0 en el TR o BT de SeneAdmin): no puede
  // iniciar turno. Se vuelve a leer el perfil por si la baja llegó
  // después de abrir la lista de trabajadores.
  val freshProfile=WorkerProfiles.all(this).firstOrNull{it.id==profile.id}?:profile
  if(!freshProfile.active){
   AlertDialog.Builder(this).setTitle("NO PUEDES INICIAR TURNO").setMessage("Este trabajador está dado de baja, por eso no puede iniciar turno.\n\nSi crees que hay un error, habla con tu patrón.").setPositiveButton("ENTENDIDO",null).show()
   return
  }
  val pinCode=input("PIN personal de 4 a 8 dígitos",true).apply{inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD}
  val dialog=AlertDialog.Builder(this).setTitle("HOLA, "+profile.name.uppercase(Locale("es","MX"))).setMessage("Introduce tu PIN para iniciar turno.").setView(pinCode)
   .setPositiveButton("CONTINUAR",null).setNegativeButton("CANCELAR",null).create()
  dialog.setOnShowListener{dialog.getButton(-1).setOnClickListener{
   if(!WorkerProfiles.verify(profile,pinCode.text.toString())){pinCode.text?.clear();pinCode.error="PIN incorrecto";return@setOnClickListener}
   WorkerTimeOff.bloqueo(this,profile.id,System.currentTimeMillis())?.let{bloqueo->
    dialog.dismiss()
    AlertDialog.Builder(this).setTitle("NO PUEDES INICIAR TURNO").setMessage(WorkerTimeOffCore.mensajeBloqueo(bloqueo)+"\n\nSi crees que hay un error, habla con tu patrón.").setPositiveButton("ENTENDIDO",null).show()
    return@setOnClickListener}
   dialog.dismiss();enterWorker(profile)
  }}
  dialog.show()
 }
 private fun enterWorker(profile:WorkerProfiles.Profile){
  val cash=input("Cuenta el efectivo que hay actualmente en caja e introduce el importe $",true)
  val dialog=AlertDialog.Builder(this).setTitle("CAJA INICIAL · "+profile.name).setMessage("Cuenta físicamente el efectivo disponible antes de comenzar tu jornada.").setView(cash)
   .setPositiveButton("COMENZAR A TRABAJAR",null).setNegativeButton("CANCELAR",null).create()
  dialog.setOnShowListener{dialog.getButton(-1).setOnClickListener{
   val amount=parseAmount(cash.text.toString())
   if(amount==null||amount<0){cash.error="Introduce una cantidad válida";return@setOnClickListener}
   dialog.dismiss();startShiftWithLatestInventory(profile.id,profile.name,profile.phone,cash.text.toString())
  }}
  dialog.show()
 }
 private lateinit var deviceLabel:TextView
 private val deviceClockHandler=Handler(Looper.getMainLooper())
 private val deviceClockTick=object:Runnable{override fun run(){if(::deviceLabel.isInitialized)deviceLabel.text="Hora del celular: "+stamp();deviceClockHandler.postDelayed(this,1000L)}}
 private fun draw(){
  val v=page("SENE")
  if(v.childCount>3)(v.getChildAt(3) as? TextView)?.text="Todo en un solo lugar, todo bajo control."
  deviceLabel=txt("Hora del celular: "+stamp())
  v.addView(deviceLabel)
  internetLabel=txt("Hora de Internet: "+internet,15f)
  v.addView(internetLabel)
  v.addView(button("INICIAR TURNO",true){if(currentPatronPin(this)==DEFAULT_PIN){AlertDialog.Builder(this).setMessage("El patrón todavía no cambió el PIN de fábrica. Pídele que entre a SOY PATRÓN y ponga su PIN nuevo.").setPositiveButton("ENTENDIDO",null).show()}else{chooseWorker()}})
  v.addView(button("SOY PATRÓN",false){refreshAfterPatron=true;val prefs=getSharedPreferences(PATRON_PREFS,Context.MODE_PRIVATE);if(currentPatronPin(this)==DEFAULT_PIN&&!prefs.getBoolean("default_pin_warning_shown",false)){forceDefaultPinChange{pin{startActivity(Intent(this,PatronActivity::class.java).putExtra("authorized_from_home",true))}}}else{pin{startActivity(Intent(this,PatronActivity::class.java).putExtra("authorized_from_home",true))}}})
  Protection.addBlindButton(this,v)
  v.addView(button("MI TURNO LABORAL",false){showWorkHistory()})
  v.addView(button("MIS VACACIONES Y PERMISOS",false){chooseWorkerForTimeOff()})
  deviceClockHandler.removeCallbacks(deviceClockTick)
  deviceClockTick.run()
  display(v)
 }
 private fun showWorkHistory(){
  val moves=Store.moves(this);val lines=StringBuilder()
  for(i in moves.length()-1 downTo 0){val item=moves.optJSONObject(i)?:continue;val line=item.optString("text");if(line.isNotBlank())lines.append(line).append("\n\n")}
  val message=if(lines.isEmpty())"Todavía no hay movimientos registrados." else lines.toString().trim()
  AlertDialog.Builder(this).setTitle("MI TURNO LABORAL").setMessage(message).setPositiveButton("CERRAR",null).show()
 }
 private fun chooseWorkerForTimeOff(){
  val profiles=WorkerProfiles.all(this)
  if(profiles.isEmpty()){
   AlertDialog.Builder(this).setTitle("SIN PERFILES DISPONIBLES")
    .setMessage("Solicita a tu patrón que te dé de alta en el sistema para ver tus vacaciones y permisos.")
    .setPositiveButton("ENTENDIDO",null).show()
   return
  }
  val content=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(8),dp(18),dp(8))}
  val scroll=ScrollView(this)
  lateinit var dialog:AlertDialog
  profiles.forEach{profile->
   content.addView(button("👤  "+profile.name,false){dialog.dismiss();showTimeOffFor(profile)})
  }
  scroll.addView(content)
  dialog=AlertDialog.Builder(this).setTitle("MIS VACACIONES Y PERMISOS").setView(scroll)
   .setNegativeButton("CERRAR",null).create()
  dialog.show()
 }
 private fun showTimeOffFor(profile:WorkerProfiles.Profile){
  val records=WorkerTimeOff.forWorker(this,profile.id)
  val text=if(records.isEmpty()){
   "Todavía no tienes vacaciones ni permisos aprobados."
  }else{
   records.joinToString("\n\n"){WorkerTimeOffCore.describe(it)}
  }
  AlertDialog.Builder(this).setTitle("VACACIONES Y PERMISOS · "+profile.name.uppercase(Locale("es","MX")))
   .setMessage(text+"\n\nSi tienes vacaciones o permisos aprobados, no puedes iniciar turno en esos días.")
   .setPositiveButton("CERRAR",null).show()
 }
}

// B5: una sola forma de guardar la ubicación de un producto (la usan igual
// la pantalla de ventas y SOY PATRÓN). La ubicación es solo local, no se avisa a SeneAdmin.
private fun Activity.saveProductLocation(codeValue:String,aisle:String,shelf:String){
 val products=Store.products(this)
 for(i in 0 until products.length()){val p=products.optJSONObject(i)?:continue;if(p.optString("code")==codeValue){p.put("aisle",aisle.trim()).put("shelf",shelf.trim());break}}
 Store.saveProducts(this,products);InventoryArchive.save(this,Store.products(this));msg("Ubicación actualizada")
}
class MainActivity:FragmentActivity(){
 private lateinit var salesDeviceClock:TextView
 private lateinit var salesInternetClock:TextView
 private val salesClockHandler=Handler(Looper.getMainLooper())
 private var salesInternetText="Consultando…"
 private var salesInternetBaseMillis=0L
 private var salesInternetBaseElapsed=0L
 private val salesClockTick=object:Runnable{override fun run(){if(::salesDeviceClock.isInitialized)salesDeviceClock.text="Hora del celular: "+stamp();salesClockHandler.postDelayed(this,1000)}}
 private val salesInternetClockTick=object:Runnable{override fun run(){
  if(salesInternetBaseMillis>0L){
   val current=salesInternetBaseMillis+(SystemClock.elapsedRealtime()-salesInternetBaseElapsed)
   salesInternetText=SimpleDateFormat("dd/MM/yyyy HH:mm:ss",Locale("es","MX")).format(Date(current))
   if(::salesInternetClock.isInitialized)salesInternetClock.text="Hora de Internet: "+salesInternetText
  }
  salesClockHandler.postDelayed(this,1000L)
 }}
 private val ticket=linkedMapOf<String,Int>();// VENTA LIBRE: renglones sin código de barras. Cada uno es su propio
// renglón del ticket (cantidad 1) con nombre y precio en centavos.
// No descuentan inventario porque no son productos guardados.
private data class FreeSaleItem(val id:String,val name:String,val priceCents:Long);private val freeSaleItems=ArrayList<FreeSaleItem>();private var freeSaleCounter=0;
// MESAS: comanda de la mesa abierta (0 = ninguna). Las líneas viven en
// mesaLines (JSONArray) y se guardan en Store.mesas en cada cambio, para
// que no se pierdan al salir de la pantalla.
private var mesaAbierta:Int=0
private var mesaLines:JSONArray=JSONArray()
private var mesasAvisoConfirmado=false
private lateinit var mesaTicketView:LinearLayout
private lateinit var mesaTotalView:TextView
private lateinit var mesaPaid:EditText
private lateinit var mesaSell:Button
private lateinit var mesaCode:EditText
private lateinit var mesaCartTitle:TextView
private var scanningTicketCorrection=false;private var scanningLocateProduct=false;private var correctionStage=0;private var correctionTicketId="";private var correctionAction="";private var correctionOriginalCode="";private lateinit var code:EditText;private lateinit var paid:EditText;private lateinit var ticketView:LinearLayout;private lateinit var totalView:TextView;private lateinit var sell:Button;private var searchQuery="";private var selectedCategory="Todos";private lateinit var gridContainer:LinearLayout;private lateinit var cartTitle:TextView;private lateinit var chipsRow:LinearLayout;private val h=Handler(Looper.getMainLooper())
 private var reportDialog:AlertDialog?=null
 private lateinit var countdownView:TextView
 private lateinit var lastSyncView:TextView
 private var pendingFinalReport=false
 private var closingInProgress=false
 private var pendingCountedCash:Double?=null
 private var refreshAfterPatron=false
 private var overtimeDialog:AlertDialog?=null
 private val lock=object:Runnable{override fun run(){
  if(::sell.isInitialized){
   updateReportCountdown()
   if(due())showReportAlert() else {sell.isEnabled=true;sell.alpha=1f}
   checkScheduledWorkdayEnd()
  }
  h.postDelayed(this,1000)
 }}
 private fun updateReportCountdown(){if(::lastSyncView.isInitialized)lastSyncView.text=SeneSync.lastSyncText(this);if(!::countdownView.isInitialized)return;val s=Store.shift(this)?:return;val remaining=(10800000L-(System.currentTimeMillis()-s.optLong("lastReport",System.currentTimeMillis()))).coerceAtLeast(0L);if(remaining==0L){countdownView.text="\u26A0 REPORTE PENDIENTE: GUARDA PARA CONTINUAR";countdownView.setTextColor(0xFFB3261E.toInt());sell.isEnabled=false;sell.alpha=0.45f}else{val total=remaining/1000;val hh=total/3600;val mm=(total%3600)/60;val ss=total%60;countdownView.text=String.format(Locale.US,"SIGUIENTE REPORTE EN: %02d:%02d:%02d",hh,mm,ss);countdownView.setTextColor(0xFF168B45.toInt())}}
 private fun due():Boolean{val s=Store.shift(this)?:return false;return System.currentTimeMillis()-s.optLong("lastReport",System.currentTimeMillis())>=10800000}
 override fun onCreate(b:Bundle?){super.onCreate(b);enforceLicenseGate(this){if(Store.shift(this)==null){startActivity(Intent(this,InicioTurnoActivity::class.java));finish();return@enforceLicenseGate};draw();h.post(lock);salesClockHandler.post(salesClockTick);refreshSalesInternetClock();if(intent.getBooleanExtra("admin_force_close",false))h.post{requestAdminForceClose()}}}
 override fun onResume(){super.onResume();if(::salesDeviceClock.isInitialized){enforceLicenseGate(this){};salesClockHandler.removeCallbacks(salesClockTick);salesClockHandler.post(salesClockTick)};if(::salesInternetClock.isInitialized)refreshSalesInternetClock();if(refreshAfterPatron){refreshAfterPatron=false;draw()}else if(::sell.isInitialized){if(due())h.post{showReportAlert()};h.post{checkScheduledWorkdayEnd()}};if(::sell.isInitialized){h.post{SeneNotifications.ensureShiftEndScheduled(this);SeneNotifications.flushPendingNotifications(this);SeneNotifications.maybeAskForNotificationPermission(this);SeneFcmTokenRegistrar.registerIfChanged(this)}}}
 override fun onDestroy(){h.removeCallbacks(lock);salesClockHandler.removeCallbacks(salesClockTick);salesClockHandler.removeCallbacks(salesInternetClockTick);super.onDestroy()}
 private fun refreshSalesInternetClock(){
  salesInternetText="Consultando…"
  if(::salesInternetClock.isInitialized)salesInternetClock.text="Hora de Internet: "+salesInternetText
  Thread{
   val value=InternetTimeCache.currentTimeMillis(this){internetTimeMillis()}
   runOnUiThread{
    if(value!=null){
     salesInternetBaseMillis=value
     salesInternetBaseElapsed=SystemClock.elapsedRealtime()
     salesClockHandler.removeCallbacks(salesInternetClockTick)
     salesInternetClockTick.run()
    }else{
     salesInternetText="No disponible"
     if(::salesInternetClock.isInitialized)salesInternetClock.text="Hora de Internet: "+salesInternetText
    }
   }
  }.start()
 }
 private fun showReportAlert(){if(closingInProgress)return;if(reportDialog?.isShowing==true)return;reportDialog=AlertDialog.Builder(this).setTitle("REPORTE CADA 3 HORAS").setMessage("Guarda el reporte de movimientos para continuar trabajando. Al guardarlo, se envía al servidor.").setCancelable(false).setPositiveButton("GUARDAR REPORTE"){_,_->sendReport(false)}.setNeutralButton("FINALIZAR TURNO"){_,_->reportDialog?.dismiss();requestFinishWorkday()}.create().also{it.setCanceledOnTouchOutside(false);it.show();it.window?.setLayout(-1,-2)}}
 private var selectedPrinterAddress:String?=null
 private var printerSocket:BluetoothSocket?=null
 private var blePrinter:CatBlePrinter?=null
 private var bleScanCallback:ScanCallback?=null
 private var bleScanHandler=Handler(Looper.getMainLooper())
 private val printerSppUuid=UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
 // L27 (auditoria 2026-12-07): el ancho de papel se guarda y SE APLICA al
 // imprimir, en SPP y en BLE. 57/58 mm: 384 puntos y 32 caracteres por linea
 // (57 mm un poco menos, 30); 80 mm: 576 puntos y 48 caracteres por linea.
 // El nombre del producto se recorta a (caracteres por linea - 6), asi con
 // 58 mm queda en 26 como antes y con 80 mm cabe mas texto.
 private fun paperWidthMm():Int{
  val w=getSharedPreferences("sene_ventas_local",0).getInt("paper_width_mm",58)
  return if(w==57||w==80)w else 58
 }
 private fun ticketCharsPerLine():Int=when(paperWidthMm()){57->30;80->48;else->32}
 private fun ticketNameMaxChars():Int=ticketCharsPerLine()-6
 private fun paperWidthDots():Int=CatProtocol.widthDotsForPaper(paperWidthMm())
 @Volatile private var isPrinting=false
 private fun tryBeginPrint():Boolean{synchronized(this){if(isPrinting)return false;isPrinting=true;return true}}
 private fun endPrint(){synchronized(this){isPrinting=false}}
 private fun isFunprintName(name:String?):Boolean{
  if(name==null)return false
  val n=name.trim().uppercase()
  if(n.contains("FUNPRINT")||n.contains("FUN PRINT"))return true
  // L28 (auditoria 2026-12-07): misma lista que CatBlePrinter.isCatPrinterName
  // (MXW009/MXW010 incluidos) y casa tambien el nombre sin separador
  // (MX06BT): el modelo seguido de una letra es el mismo modelo.
  val models=listOf("MX05","MX06","MX07","MX08","MX09","MX10","MX11","MX12","MX13","MXW01","MXW009","MXW010","GB01","GB02","GB03","GT01","C9","C15","C17","C18","C20","C23","C31","X6","X5","PD01","M2","M3","M5")
  return models.any{n==it||n.startsWith(it+"-")||n.startsWith(it+"_")||n.startsWith(it+" ")||(n.startsWith(it)&&n.length>it.length&&n[it.length].isLetter())}
 }
 // L29 (auditoria 2026-12-07): los "3 intentos" son 3 reintentos de verdad:
 // cada intento prueba las 3 variantes de socket (seguro, inseguro y
 // reflexion), con una pausa corta entre intentos. Se llama siempre desde
 // un hilo en segundo plano, nunca desde la pantalla.
 private fun openPrinterSocket(device:BluetoothDevice):BluetoothSocket?{
  repeat(3){attempt->
   openPrinterSocketOnce(device)?.let{return it}
   if(attempt<2){try{Thread.sleep(500)}catch(_:InterruptedException){}}
  }
  return null
 }
 private fun openPrinterSocketOnce(device:BluetoothDevice):BluetoothSocket?{
  try{BluetoothAdapter.getDefaultAdapter()?.cancelDiscovery()}catch(_:Exception){}
  try{
   val s=device.createRfcommSocketToServiceRecord(printerSppUuid)
   try{s.connect();return s}catch(_:Exception){try{s.close()}catch(_:Exception){}}
  }catch(_:Exception){}
  try{
   val s=device.createInsecureRfcommSocketToServiceRecord(printerSppUuid)
   try{s.connect();return s}catch(_:Exception){try{s.close()}catch(_:Exception){}}
  }catch(_:Exception){}
  try{
   val m=device.javaClass.getMethod("createRfcommSocket",Int::class.javaPrimitiveType)
   val s=m.invoke(device,1) as BluetoothSocket
   try{s.connect();return s}catch(_:Exception){try{s.close()}catch(_:Exception){}}
  }catch(_:Exception){}
  return null
 }
 // Tickets pendientes de imprimir: si la impresora no está conectada cuando se
 // manda a imprimir un ticket, el ticket se guarda aquí y se imprime solo
 // cuando la impresora se conecte, o con el botón IMPRIMIR TICKETS PENDIENTES.
 private data class PendingTicket(val ticketId:String,val total:Double,val items:List<JSONObject>,val date:String)
 private fun savePendingTicket(ticketId:String,total:Double,items:List<JSONObject>){
  val prefs=getSharedPreferences("sene_ventas_local",0)
  try{
   val arr=JSONArray(prefs.getString("pending_tickets","[]")?:"[]")
   for(i in 0 until arr.length()){if(arr.optJSONObject(i)?.optString("ticketId")==ticketId)return}
   val itemsArr=JSONArray()
   for(it in items)itemsArr.put(it)
   arr.put(JSONObject().put("ticketId",ticketId).put("total",total).put("date",items.firstOrNull()?.optString("time").orEmpty().ifBlank{stamp()}).put("items",itemsArr))
   prefs.edit().putString("pending_tickets",arr.toString()).apply()
  }catch(_:Exception){}
 }
 private fun loadPendingTickets():ArrayList<PendingTicket>{
  val out=ArrayList<PendingTicket>()
  try{
   val arr=JSONArray(getSharedPreferences("sene_ventas_local",0).getString("pending_tickets","[]")?:"[]")
   for(i in 0 until arr.length()){
    val o=arr.optJSONObject(i)?:continue
    val itemsArr=o.optJSONArray("items")?:JSONArray()
    val items=ArrayList<JSONObject>()
    for(j in 0 until itemsArr.length()){itemsArr.optJSONObject(j)?.let{items.add(it)}}
    out.add(PendingTicket(o.optString("ticketId"),o.optDouble("total"),items,o.optString("date").ifBlank{items.firstOrNull()?.optString("time").orEmpty().ifBlank{stamp()}}))
   }
  }catch(_:Exception){}
  return out
 }
 private fun removePendingTicket(ticketId:String){
  val prefs=getSharedPreferences("sene_ventas_local",0)
  try{
   val arr=JSONArray(prefs.getString("pending_tickets","[]")?:"[]")
   val kept=JSONArray()
   for(i in 0 until arr.length()){
    val o=arr.optJSONObject(i)?:continue
    if(o.optString("ticketId")!=ticketId)kept.put(o)
   }
   prefs.edit().putString("pending_tickets",kept.toString()).apply()
  }catch(_:Exception){}
 }
 private fun pendingTicketCount():Int{
  return try{JSONArray(getSharedPreferences("sene_ventas_local",0).getString("pending_tickets","[]")?:"[]").length()}catch(_:Exception){0}
 }
 private fun printPendingTickets(){
  if(getSharedPreferences("sene_ventas_local",0).getString("printer_address",null).isNullOrBlank()){runOnUiThread{msg("Primero selecciona y conecta una impresora compatible")};return}
  if(isPrinting){runOnUiThread{msg("Ya hay una impresión en curso. Espera a que termine.")};return}
  val tickets=loadPendingTickets()
  if(tickets.isEmpty())return
  printPendingNext(tickets,0)
 }
 private fun printPendingNext(tickets:List<PendingTicket>,index:Int){
  if(index>=tickets.size)return
  val t=tickets[index]
  printReceiptIfConfigured(t.ticketId,t.total,t.items,fromQueue=true,onDone={ok->
   if(ok){removePendingTicket(t.ticketId);printPendingNext(tickets,index+1)}
   else{val remaining=tickets.size-index;runOnUiThread{msg("No se pudo imprimir un ticket. Quedan "+remaining+" pendientes.")};printPendingNext(tickets,index+1)}
  },saleDate=t.date)
 }
 // No se pudo imprimir: el ticket queda guardado para imprimirlo cuando la
 // impresora se conecte. Si ya venía de la lista de pendientes, no se duplica.
 private fun failPrint(ticketId:String,total:Double,items:List<JSONObject>,fromQueue:Boolean){
  if(!fromQueue)savePendingTicket(ticketId,total,items)
  runOnUiThread{msg("No se pudo imprimir. El ticket quedó guardado y se imprimirá cuando la impresora se conecte.")}
 }
 private fun printReceiptIfConfigured(ticketId:String,total:Double,items:List<JSONObject>,fromQueue:Boolean=false,onDone:((Boolean)->Unit)?=null,saleDate:String?=null){
  val prefs=getSharedPreferences("sene_ventas_local",0)
  val address=prefs.getString("printer_address",null)?:run{failPrint(ticketId,total,items,fromQueue);onDone?.invoke(false);return}
  if(prefs.getString("printer_kind",null)=="ble"){printBleReceipt(ticketId,total,items,fromQueue,onDone,saleDate);return}
  if(Build.VERSION.SDK_INT>=31&&checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED){failPrint(ticketId,total,items,fromQueue);onDone?.invoke(false);return}
  if(!tryBeginPrint()){failPrint(ticketId,total,items,fromQueue);onDone?.invoke(false);return}
  val printedDate=saleDate?.takeIf{it.isNotBlank()}?:items.firstOrNull()?.optString("time")?.takeIf{it.isNotBlank()}?:stamp()
  Thread{
   var socket:BluetoothSocket?=printerSocket
   try{
    if(socket==null||!socket.isConnected){
     val adapter=BluetoothAdapter.getDefaultAdapter()
     val connected=if(adapter==null)null else openPrinterSocket(adapter.getRemoteDevice(address))
     if(connected==null){failPrint(ticketId,total,items,fromQueue);endPrint();onDone?.invoke(false);return@Thread}
     socket=connected;printerSocket=connected
    }
    val activeSocket=socket
    if(activeSocket==null){failPrint(ticketId,total,items,fromQueue);endPrint();onDone?.invoke(false);return@Thread}
    val out=java.io.ByteArrayOutputStream()
    out.write(byteArrayOf(0x1B,0x40))
    out.write("SENE VENTAS\nCOMPROBANTE DE VENTA\n".toByteArray(Charsets.UTF_8))
    out.write(("FECHA: "+printedDate+"\n").toByteArray(Charsets.UTF_8))
    for(item in items){
     val name=item.optString("name").take(ticketNameMaxChars())
     val qty=item.optInt("qty",1)
     val amount=Store.money(item.optDouble("subtotal"))
     out.write(("$name x$qty  $amount\n").toByteArray(Charsets.UTF_8))
    }
    out.write(("\nTOTAL: "+Store.money(total)+"\n").toByteArray(Charsets.UTF_8))
    // M6: la Funprint por SPP lleva el mismo código de barras Code 128 que
    // la ruta SPP normal; sin él el ticket impreso no sirve para corregir.
    out.write("ESCANEA PARA CORREGIR ESTA VENTA\n".toByteArray(Charsets.UTF_8))
     // Código de barras Code 128 con el código corto (decisión del dueño
     // 2026-12-06: el QR no lo leía el escáner). GS h = alto 100 puntos,
     // GS w = módulo 2 puntos, GS H 0 = sin texto bajo el código. "{B"
     // elige el juego de caracteres B (letras mayúsculas y números).
     out.write(byteArrayOf(0x1D,0x68,0x64))
     out.write(byteArrayOf(0x1D,0x77,0x02))
     out.write(byteArrayOf(0x1D,0x48,0x00))
     val barcodeData=("{B"+ticketShortCode(ticketId)).toByteArray(Charsets.UTF_8)
     out.write(byteArrayOf(0x1D,0x6B,0x49,barcodeData.size.toByte()))
     out.write(barcodeData)
     out.write(("\nFOLIO: "+ticketId+"\n").toByteArray(Charsets.UTF_8))
    out.write("\n\n\n".toByteArray(Charsets.UTF_8))
    out.write(byteArrayOf(0x1D,0x56,0x00))
    activeSocket.outputStream.write(out.toByteArray());activeSocket.outputStream.flush()
    removePendingTicket(ticketId)
    runOnUiThread{msg("Ticket enviado a la impresora Bluetooth")}
    endPrint();onDone?.invoke(true)
   }catch(e:Exception){try{socket?.close()}catch(_:Exception){};printerSocket=null;failPrint(ticketId,total,items,fromQueue);endPrint();onDone?.invoke(false)}
  }.start()
 }
 private fun buildBleTicketLines(ticketId:String,total:Double,items:List<JSONObject>,saleDate:String?=null):List<String>{
  val lines=ArrayList<String>()
  lines.add("SENE VENTAS");lines.add("COMPROBANTE DE VENTA");lines.add("FECHA: "+(saleDate?.takeIf{it.isNotBlank()}?:items.firstOrNull()?.optString("time")?.takeIf{it.isNotBlank()}?:stamp()))
  for(item in items){
   val name=item.optString("name").take(ticketNameMaxChars())
   val qty=item.optInt("qty",1)
   val amount=Store.money(item.optDouble("subtotal"))
   lines.add("$name x$qty  $amount")
  }
  lines.add("");lines.add("TOTAL: "+Store.money(total));lines.add("ESCANEA PARA CORREGIR ESTA VENTA")
  return lines
 }
 private fun printBleReceipt(ticketId:String,total:Double,items:List<JSONObject>,fromQueue:Boolean=false,onDone:((Boolean)->Unit)?=null,saleDate:String?=null){
  val prefs=getSharedPreferences("sene_ventas_local",0)
  val address=prefs.getString("printer_address",null)?:run{failPrint(ticketId,total,items,fromQueue);onDone?.invoke(false);return}
  if(Build.VERSION.SDK_INT>=31&&checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED){failPrint(ticketId,total,items,fromQueue);onDone?.invoke(false);return}
  if(!tryBeginPrint()){failPrint(ticketId,total,items,fromQueue);onDone?.invoke(false);return}
  Thread{
   try{
    val bitmap=CatProtocol.renderTicketBitmap(buildBleTicketLines(ticketId,total,items,saleDate),ticketShortCode(ticketId),ticketId,widthDots=paperWidthDots())
    val ok=printBleBitmapBlocking(address,bitmap)
    if(ok){removePendingTicket(ticketId);runOnUiThread{msg("Ticket enviado a la impresora Bluetooth")};endPrint();onDone?.invoke(true)}
    else{failPrint(ticketId,total,items,fromQueue);endPrint();onDone?.invoke(false)}
   }catch(e:Exception){failPrint(ticketId,total,items,fromQueue);endPrint();onDone?.invoke(false)}
  }.start()
 }
 private fun printBleBitmapBlocking(address:String,bitmap:Bitmap):Boolean{
  var printer=blePrinter
  if(printer==null||printer.address!=address){printer?.disconnect();printer=CatBlePrinter(this,address);blePrinter=printer}
  if(!printer.isConnected&&!printer.connectBlocking())return false
  return printer.printBitmapBlocking(bitmap)
 }
 private fun printBleTest(){
  val prefs=getSharedPreferences("sene_ventas_local",0)
  val address=prefs.getString("printer_address",null)
  if(address.isNullOrBlank()){msg("Primero selecciona y conecta una impresora compatible");return}
  Thread{
   try{
    val bitmap=CatProtocol.renderTicketBitmap(listOf("SENE VENTAS","PRUEBA DE IMPRESION","Bluetooth BLE / Funprint","","Conexion correcta"),null,widthDots=paperWidthDots())
    val ok=printBleBitmapBlocking(address,bitmap)
    runOnUiThread{if(ok)msg("Ticket de prueba enviado a la impresora") else msg("Falló la impresión. Comprueba papel, conexión y que la impresora esté encendida.")}
   }catch(e:Exception){runOnUiThread{msg("Falló la impresión. Comprueba papel, conexión y que la impresora esté encendida.")}}
  }.start()
 }
 private fun showPrinterSetup(){
  val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(12));setBackgroundColor(SENE_BG)}
  panel.addView(TextView(this).apply{text="IMPRESORAS BLUETOOTH COMPATIBLES";textSize=16f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(SENE_TEXT);setPadding(0,dp(4),0,dp(8))})
  fun legend(label:String,detail:String,color:Int){
   val card=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(12),dp(10),dp(12),dp(10));background=rounded(0xFFFFFFFF.toInt(),12,SENE_BORDER)}
   card.addView(TextView(this).apply{text=label;textSize=13f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(color)})
   card.addView(TextView(this).apply{text=detail;textSize=12f;setTextColor(SENE_MUTED);setPadding(0,dp(3),0,0)})
   val lp=LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(6);panel.addView(card,lp)
  }
  legend("COMPATIBLE","Térmicas ESC/POS Bluetooth clásico SPP; formatos de 57 mm, 58 mm y 80 mm. Incluye Funprint (MX06, C9 y similares).",0xFF168B45.toInt())
  legend("FUNPRINT POR BLUETOOTH (BLE)","Las Funprint MX10, MX06, C9 y similares se buscan con el botón BUSCAR FUNPRINT POR BLUETOOTH. No necesitan vincularse en los ajustes de Android; solo enciende la impresora y búscala aquí.",0xFF168B45.toInt())
  legend("COMPATIBLE POR FORMATO","Papel térmico de 57 mm, 58 mm y 80 mm en equipos que acepten comandos ESC/POS.",0xFF168B45.toInt())
  panel.addView(TextView(this).apply{text="Para las clásicas: primero vincula la impresora desde los ajustes Bluetooth de Android (si te pide PIN, prueba 0000). Si es Funprint, cierra la app Fun Print antes de conectar, porque la impresora solo se conecta a una app a la vez. Después vuelve aquí y selecciona el dispositivo vinculado. Para Funprint MX10 usa el botón BUSCAR FUNPRINT POR BLUETOOTH: no necesita estar vinculada.";textSize=12f;setTextColor(SENE_MUTED);setPadding(0,dp(8),0,dp(8))})
  val status=TextView(this).apply{text="Impresora: "+(getSharedPreferences("sene_ventas_local",0).getString("printer_name",null)?: "Sin configurar");textSize=13f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(SENE_TEXT);setPadding(dp(12),dp(10),dp(12),dp(10));background=rounded(SENE_TINT,12)}
  panel.addView(status)
  // L27 (auditoria 2026-12-07): selector de ancho de papel (57/58/80 mm).
  // Se guarda en SharedPreferences y se aplica de verdad al imprimir
  // (SPP: caracteres por linea; BLE: ancho en puntos del bitmap).
  val widthLabel=TextView(this).apply{text="Ancho de papel: "+paperWidthMm()+" mm";textSize=13f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(SENE_TEXT);setPadding(dp(12),dp(10),dp(12),dp(10));background=rounded(SENE_TINT,12)}
  panel.addView(widthLabel)
  panel.addView(button("CAMBIAR ANCHO DE PAPEL",false){
   val widths=intArrayOf(57,58,80)
   val labels=arrayOf("57 mm (papel angosto)","58 mm (la más común)","80 mm (papel ancho)")
   AlertDialog.Builder(this).setTitle("ANCHO DE PAPEL").setSingleChoiceItems(labels,widths.indexOf(paperWidthMm())){d,which->
    getSharedPreferences("sene_ventas_local",0).edit().putInt("paper_width_mm",widths[which]).apply()
    widthLabel.text="Ancho de papel: "+widths[which]+" mm"
    msg("Ancho de papel: "+widths[which]+" mm. Los tickets se imprimirán con ese ancho.")
    d.dismiss()
   }.setNegativeButton("CANCELAR",null).show()
  })
  val dialog=AlertDialog.Builder(this).setTitle("CONECTE SU IMPRESORA").setView(ScrollView(this).apply{addView(panel)}).setNegativeButton("CERRAR",null).create()
  panel.addView(button("ABRIR AJUSTES BLUETOOTH",false){try{startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))}catch(_:Exception){msg("No se pudieron abrir los ajustes Bluetooth")}})
  panel.addView(button("BUSCAR IMPRESORAS VINCULADAS"){loadPairedPrinters(panel,status)})
  panel.addView(button("BUSCAR FUNPRINT POR BLUETOOTH"){scanBlePrinters(panel,status)})
  panel.addView(button("IMPRIMIR TICKET DE PRUEBA",false){printPrinterTest()})
  val pendingCount=pendingTicketCount()
  if(pendingCount>0)panel.addView(button("IMPRIMIR TICKETS PENDIENTES ("+pendingCount+")"){printPendingTickets()})
  panel.addView(button("DESVINCULAR DE SENE",false){
   printerSocket?.close();printerSocket=null
   blePrinter?.disconnect();blePrinter=null
   getSharedPreferences("sene_ventas_local",0).edit().remove("printer_address").remove("printer_name").remove("printer_kind").apply()
   status.text="Impresora: Sin configurar";msg("Impresora quitada de SENE")
  })
  dialog.show()
 }
 private fun loadPairedPrinters(panel:LinearLayout,status:TextView){
  if(Build.VERSION.SDK_INT>=31&&checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED){
   requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT),8201);return
  }
  val adapter=BluetoothAdapter.getDefaultAdapter()
  if(adapter==null){msg("Este dispositivo no admite Bluetooth");return}
  if(!adapter.isEnabled){try{startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))}catch(_:Exception){};msg("Activa Bluetooth y vuelve a buscar");return}
  try{
   val devices=adapter.bondedDevices?.toList()?.sortedBy{it.name?:it.address}?:emptyList()
   if(devices.isEmpty()){msg("No hay impresoras vinculadas. Vincula primero la impresora en los ajustes Bluetooth de Android.");return}
   val names=devices.map{val n=it.name?: "Dispositivo sin nombre";val shown=if(isFunprintName(n))n+" (Funprint)" else n;shown+"\\n"+it.address}.toTypedArray()
   AlertDialog.Builder(this).setTitle("DISPOSITIVOS VINCULADOS").setItems(names){_,which->
    val device=devices[which]
    connectPrinter(device,status)
   }.setNegativeButton("Cancelar",null).show()
  }catch(e:SecurityException){msg("Android no concedió permiso para consultar dispositivos Bluetooth")}
 }
 private fun scanBlePrinters(panel:LinearLayout,status:TextView){
  if(Build.VERSION.SDK_INT>=31){
   val needScan=checkSelfPermission(android.Manifest.permission.BLUETOOTH_SCAN)!=PackageManager.PERMISSION_GRANTED
   val needConnect=checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED
   if(needScan||needConnect){requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_SCAN,android.Manifest.permission.BLUETOOTH_CONNECT),8202);return}
  }
  val adapter=BluetoothAdapter.getDefaultAdapter()
  if(adapter==null){msg("Este dispositivo no admite Bluetooth");return}
  if(!adapter.isEnabled){try{startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))}catch(_:Exception){};msg("Activa Bluetooth y vuelve a buscar");return}
  val scanner=try{adapter.bluetoothLeScanner}catch(_:Exception){null}
  if(scanner==null){msg("Este teléfono no puede buscar por Bluetooth BLE");return}
  val found=LinkedHashMap<String,BluetoothDevice>()
  val callback=object:ScanCallback(){
   override fun onScanResult(callbackType:Int,result:ScanResult){
    try{
     val device=result.device?:return
     val name=try{device.name}catch(_:Exception){null}?:result.scanRecord?.deviceName
     val services=result.scanRecord?.serviceUuids?.map{it.uuid.toString().lowercase()}?:emptyList()
     val isPrinterService=services.any{it in CatBlePrinter.PRINTER_SERVICE_UUIDS}
     if(CatBlePrinter.isCatPrinterName(name)||isPrinterService)found[device.address]=device
    }catch(_:Exception){}
   }
   override fun onScanFailed(errorCode:Int){runOnUiThread{msg("No se pudo buscar por Bluetooth. Intenta de nuevo.")}}
  }
  bleScanCallback=callback
  msg("Buscando impresoras Funprint cerca...")
  try{scanner.startScan(null,ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),callback)}catch(e:SecurityException){msg("Android no concedió permiso para buscar por Bluetooth");return}
  bleScanHandler.postDelayed({
   try{scanner.stopScan(callback)}catch(_:Exception){}
   bleScanCallback=null
   if(found.isEmpty()){msg("No se encontró ninguna impresora Funprint cerca. Enciéndela y vuelve a buscar.");return@postDelayed}
   val devices=found.values.sortedBy{try{it.name}catch(_:Exception){null}?:it.address}
   val names=devices.map{val n=try{it.name}catch(_:Exception){null}?: "Impresora sin nombre";n+" (Funprint)\n"+it.address}.toTypedArray()
   AlertDialog.Builder(this).setTitle("FUNPRINT CERCA").setItems(names){_,which->connectBlePrinter(devices[which],status)}.setNegativeButton("Cancelar",null).show()
  },8000)
 }
 private fun connectBlePrinter(device:BluetoothDevice,status:TextView){
  Thread{
   try{
    val name=try{device.name?:device.address}catch(_:Exception){device.address}
    val printer=CatBlePrinter(this,device.address)
    if(!printer.connectBlocking()){runOnUiThread{msg("No se pudo conectar a la Funprint. Enciéndela, acércala y vuelve a intentar.")};return@Thread}
    try{printerSocket?.close()}catch(_:Exception){}
    printerSocket=null
    blePrinter?.disconnect()
    blePrinter=printer
    getSharedPreferences("sene_ventas_local",0).edit().putString("printer_address",device.address).putString("printer_name",name).putString("printer_kind","ble").apply()
    runOnUiThread{status.text="IMPRESORA CONECTADA: "+name+" (Funprint)";msg("Impresora conectada. Ya puedes imprimir el ticket de prueba.")}
    printPendingTickets()
   }catch(e:Exception){runOnUiThread{msg("No se pudo conectar a la Funprint. Enciéndela, acércala y vuelve a intentar.")}}
  }.start()
 }
 private fun connectPrinter(device:BluetoothDevice,status:TextView){
  Thread{
   try{
    val connected=openPrinterSocket(device)?:throw Exception("sin conexion")
    printerSocket?.close();printerSocket=connected
    try{blePrinter?.disconnect()}catch(_:Exception){}
    blePrinter=null
    val name=try{device.name?:device.address}catch(_:Exception){device.address}
    getSharedPreferences("sene_ventas_local",0).edit().putString("printer_address",device.address).putString("printer_name",name).putString("printer_kind","spp").apply()
    runOnUiThread{status.text="IMPRESORA CONECTADA: "+name;msg("Impresora conectada. Ya puedes imprimir el ticket de prueba.")}
    printPendingTickets()
   }catch(e:Exception){
    runOnUiThread{msg("No se pudo conectar. Si es Funprint, cierra la app Fun Print y vuelve a intentar; verifica que no esté conectada a otro equipo.")}
   }
  }.start()
 }
 private fun printPrinterTest(){
  val prefs=getSharedPreferences("sene_ventas_local",0)
  if(prefs.getString("printer_kind",null)=="ble"){printBleTest();return}
  val activeSocket=printerSocket
  if(activeSocket==null||!activeSocket.isConnected){msg("Primero selecciona y conecta una impresora compatible");return}
  Thread{
   try{
    val bytes=byteArrayOf(0x1B,0x40)+
     "SENE VENTAS\\nPRUEBA DE IMPRESION\\nBluetooth SPP / ESC-POS\\n\\nConexion correcta\\n\\n\\n".toByteArray(Charsets.UTF_8)+
     byteArrayOf(0x1D,0x56,0x00)
    activeSocket.outputStream.write(bytes);activeSocket.outputStream.flush()
    runOnUiThread{msg("Ticket de prueba enviado a la impresora")}
   }catch(e:Exception){runOnUiThread{msg("Falló la impresión. Comprueba papel, conexión y compatibilidad ESC/POS.")}}
  }.start()
 }
 private fun onPrinterPermissionGranted(){
  if(Build.VERSION.SDK_INT<31||checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED)showPrinterSetup()
 }
 override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){
  super.onRequestPermissionsResult(requestCode,permissions,grantResults)
  if(requestCode==8201){if(grantResults.isNotEmpty()&&grantResults[0]==PackageManager.PERMISSION_GRANTED)showPrinterSetup()else msg("Se necesita permiso Bluetooth para mostrar impresoras vinculadas")}
  else if(requestCode==8202){if(grantResults.isNotEmpty()&&grantResults.all{it==PackageManager.PERMISSION_GRANTED})showPrinterSetup()else msg("Se necesita permiso Bluetooth para buscar impresoras Funprint")}
  // A15: 8202 es solo Bluetooth. El permiso de avisos es 8203
  // (SeneNotifications.NOTIFICATION_PERMISSION_REQUEST) y lleva su propia rama.
  else if(requestCode==SeneNotifications.NOTIFICATION_PERMISSION_REQUEST){SeneNotifications.onNotificationPermissionResult(this,grantResults.isNotEmpty()&&grantResults[0]==PackageManager.PERMISSION_GRANTED)}
 }
 private fun clearScanState(){scanningLocateProduct=false;scanningTicketCorrection=false;correctionStage=0;correctionTicketId="";correctionAction="";correctionOriginalCode=""}
 private fun beginTicketCorrection(){
  AlertDialog.Builder(this).setTitle("CORRECCIÓN DE VENTA")
   .setMessage("Escanea el código de barras del ticket que deseas corregir. También se aceptan tickets anteriores con folio completo.")
   .setPositiveButton("ESCANEAR TICKET"){_,_->scanningTicketCorrection=true;openScanner()}
   .setNegativeButton("CANCELAR",null).show()
 }
 // Código corto del ticket: últimos 12 caracteres del folio (último bloque
 // del UUID). El código de barras lleva este código corto.
 private fun ticketShortCode(ticketId:String):String=ticketId.takeLast(12).uppercase()
 private fun handleTicketCorrectionScan(value:String){
  val sales=Store.sales(this);var foundId:String?=null
  if(value.startsWith("SENE-TICKET:")){
   for(i in 0 until sales.length()){if(sales.optJSONObject(i)?.optString("ticketId")==value){foundId=value;break}}
  }else{
   val code=value.trim().uppercase()
   if(code.length!=12){msg("Escanea el código de barras completo del ticket (12 caracteres)");return}
   for(i in sales.length()-1 downTo 0){val id=sales.optJSONObject(i)?.optString("ticketId").orEmpty();if(id.isNotBlank()&&ticketShortCode(id)==code){foundId=id;break}}
   if(foundId==null){msg("Ese código no corresponde a un ticket SENE");return}
  }
  if(foundId==null){msg("No se encontró el ticket. Verifica que sea un comprobante SENE vigente.");return}
  correctionTicketId=foundId
  var ticketDate="";var ticketTotalCents=0L
  for(i in 0 until sales.length()){val row=sales.optJSONObject(i)?:continue;if(row.optString("ticketId")==foundId){if(ticketDate.isBlank()&&row.optString("type","SALE")=="SALE")ticketDate=row.optString("time");ticketTotalCents+=Store.moneyToCents(row.optDouble("subtotal",0.0))}}
  AlertDialog.Builder(this).setTitle("TICKET LOCALIZADO")
   .setMessage("Folio: "+foundId+"\nFecha: "+ticketDate.ifBlank{"-" }+"\nTotal: "+Store.moneyCents(ticketTotalCents))
   .setItems(arrayOf("CAMBIAR PRODUCTO","ELIMINAR PRODUCTO")){_,which->
    correctionAction=if(which==0)"REPLACE" else "DELETE";correctionStage=1
    msg("Escanea el producto original que aparece en el ticket");openScanner()
   }.setNegativeButton("CANCELAR",null).show()
 }
 private fun beginLocateProduct(){
  val codeBox=input("Escribe el código si el escáner no lo lee")
  val content=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8));addView(TextView(this@MainActivity).apply{text="Escanea el código del producto para ver en qué pasillo y estante está.";textSize=14f;setTextColor(SENE_TEXT)});addView(codeBox)}
  AlertDialog.Builder(this).setTitle("LOCALIZA UN PRODUCTO").setView(content)
   .setPositiveButton("ESCANEAR"){_,_->scanningLocateProduct=true;openScanner()}
   .setNeutralButton("BUSCAR"){_,_->val c=codeBox.text.toString().trim();if(c.isBlank())msg("Escribe o escanea un código") else handleLocateProductScan(c)}
   .setNegativeButton("CANCELAR",null).show()
 }
 private fun handleLocateProductScan(codeValue:String){
  val products=Store.products(this);var found:JSONObject?=null
  for(i in 0 until products.length()){val item=products.optJSONObject(i);if(item?.optString("code")==codeValue){found=item;break}}
  if(found==null){msg("Producto no encontrado");return}
  val item=found!!
  val aisle=item.optString("aisle");val shelf=item.optString("shelf")
  val location=if(aisle.isBlank()&&shelf.isBlank())"Este producto no tiene estante o pasillo asignado."
   else listOf(aisle.takeIf{it.isNotBlank()}?.let{"Pasillo: $it"},shelf.takeIf{it.isNotBlank()}?.let{"Estante: $it"}).joinToString("\n")
  AlertDialog.Builder(this).setTitle(item.optString("name"))
   .setMessage("Código: "+codeValue+"\nPrecio: "+Store.money(item.optDouble("price"))+"\nExistencia: "+item.optInt("stock")+"\n\n"+location)
   .setPositiveButton("ESCANEAR OTRO"){_,_->scanningLocateProduct=true;openScanner()}
   .setNeutralButton("ASIGNAR UBICACIÓN"){_,_->changeProductLocation(codeValue,item)}
   .setNegativeButton("CERRAR",null).show()
 }
 private fun changeProductLocation(codeValue:String,item:JSONObject){
  val aisle=input("Pasillo (opcional)").apply{setText(item.optString("aisle"))}
  val shelf=input("Número de estante (opcional)",true).apply{setText(item.optString("shelf"))}
  val box=LinearLayout(this).apply{orientation=1;setPadding(dp(18),dp(8),dp(18),dp(8));addView(aisle);addView(shelf)}
  AlertDialog.Builder(this).setTitle("Ubicación del producto").setView(box).setPositiveButton("GUARDAR"){_,_->saveProductLocation(codeValue,aisle.text.toString(),shelf.text.toString())}.setNegativeButton("Cancelar",null).show()
 }
 private fun handleCorrectionProductScan(value:String){
  if(correctionStage==1){
   val sales=Store.sales(this);var available=false
   for(i in 0 until sales.length()){
    val row=sales.optJSONObject(i)?:continue
    if(row.optString("ticketId")==correctionTicketId&&row.optString("type","SALE")=="SALE"&&row.optString("code")==value){
     var already=0
     for(j in 0 until sales.length()){val prior=sales.optJSONObject(j)?:continue;if(prior.optString("ticketId")==correctionTicketId&&prior.optString("sourceCode")==value&&(prior.optString("type")=="SALE_DELETE"||prior.optString("type")=="SALE_REPLACE_OLD"))already+=prior.optInt("qty",1)}
     if(already<row.optInt("qty",1))available=true
    }
   }
   if(!available){correctionStage=0;msg("El producto no pertenece al ticket o ya fue corregido en su totalidad");return}
   correctionOriginalCode=value
   if(correctionAction=="DELETE")askCorrectionReason(null)
   else{correctionStage=2;msg("Ahora escanea el producto nuevo que entregarás al cliente");openScanner()}
   return
  }
  if(correctionStage==2){
   val newCode=value.trim()
   val products=Store.products(this);var newProduct:JSONObject?=null
   for(i in 0 until products.length()){val item=products.optJSONObject(i)?:continue;if(item.optString("code")==newCode){newProduct=item;break}}
   if(newProduct==null){msg("El producto nuevo no existe en el inventario. Escanea otro producto.");return}
   if(newProduct.optInt("stock")<1){msg("El producto nuevo no tiene existencia. Escanea otro producto.");return}
   askCorrectionReason(newCode)
  }
 }
 private fun askCorrectionReason(newCode:String?){
  val reason=input("Describe el motivo de la corrección")
  val all=Store.sales(this);var original:JSONObject?=null
  for(i in 0 until all.length()){val row=all.optJSONObject(i)?:continue;if(row.optString("ticketId")==correctionTicketId&&row.optString("type","SALE")=="SALE"&&row.optString("code")==correctionOriginalCode){original=row;break}}
  val oldPrice=original?.optDouble("price",0.0)?:0.0
  var newPrice=0.0;var newName=""
  if(newCode!=null){val products=Store.products(this);for(i in 0 until products.length()){val item=products.optJSONObject(i)?:continue;if(item.optString("code")==newCode){newPrice=item.optDouble("price");newName=item.optString("name");break}}}
  val summary=if(newCode==null)"PRODUCTO: "+(original?.optString("name")?:"-")+"\nVALOR A DEVOLVER: "+Store.money(oldPrice)+"\nEl producto regresará al inventario, salvo que marques DAÑADO." else "PRODUCTO ORIGINAL: "+(original?.optString("name")?:"-")+"\nVALOR ORIGINAL: "+Store.money(oldPrice)+"\nPRODUCTO NUEVO: "+newName+"\nVALOR NUEVO: "+Store.money(newPrice)+"\n"+if(newPrice>oldPrice)"DIFERENCIA A COBRAR: "+Store.money(newPrice-oldPrice)+"\nEl producto original regresará al inventario, salvo que marques DAÑADO." else if(newPrice<oldPrice)"DIFERENCIA A DEVOLVER: "+Store.money(oldPrice-newPrice)+"\nEl producto original regresará al inventario, salvo que marques DAÑADO." else "SIN DIFERENCIA DE PRECIO\nEl producto original regresará al inventario, salvo que marques DAÑADO."
  val damaged=CheckBox(this).apply{text="El producto está dañado (no regresa al inventario disponible)";textSize=13f;setTextColor(0xFFB3261E.toInt());isChecked=false;visibility=View.VISIBLE};val content=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8));addView(TextView(this@MainActivity).apply{text=summary;textSize=13f;setTextColor(SENE_TEXT);setPadding(0,0,0,dp(10))});addView(damaged);addView(TextView(this@MainActivity).apply{text="MOTIVO DE LA CORRECCIÓN";textSize=12f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(SENE_MUTED)});addView(reason)}
  val dialog=AlertDialog.Builder(this).setTitle("MOTIVO DE LA CORRECCIÓN").setView(content)
   .setPositiveButton("CONFIRMAR",null).setNegativeButton("CANCELAR"){_,_->clearScanState()}.create()
  dialog.setOnShowListener{
   dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
    if(reason.text.isBlank()){reason.error="Describe el motivo"}else{val detail=reason.text.toString().trim();dialog.dismiss();applyTicketCorrection(newCode,detail,damaged.isChecked)}
   }
  }
  dialog.show()
 }
 private fun applyTicketCorrection(newCode:String?,reason:String,damaged:Boolean=false){
  val sales=Store.sales(this);var original:JSONObject?=null
  for(i in 0 until sales.length()){val row=sales.optJSONObject(i)?:continue;if(row.optString("ticketId")==correctionTicketId&&row.optString("type","SALE")=="SALE"&&row.optString("code")==correctionOriginalCode){original=row;break}}
  val sold=original?:run{msg("No se pudo recuperar el producto original");correctionStage=0;return}
  val oldPrice=sold.optDouble("price");val products=Store.products(this)
  var oldProduct:JSONObject?=null;var newProduct:JSONObject?=null
  for(i in 0 until products.length()){val item=products.optJSONObject(i)?:continue;if(item.optString("code")==correctionOriginalCode)oldProduct=item;if(newCode!=null&&item.optString("code")==newCode)newProduct=item}
  // M8: si el producto original ya no existe en el inventario, la ELIMINAR
  // pura sigue: se registra la devolución sin regreso de stock.
  if(newCode!=null&&(newProduct==null||newProduct!!.optInt("stock")<1)){msg("El producto nuevo no existe o no tiene existencia");correctionStage=0;return}
  if(newCode!=null&&newCode==correctionOriginalCode){msg("Seleccionaste el mismo producto. No hay cambios que registrar.");correctionStage=0;return}
  val newPrice=newProduct?.optDouble("price")?:0.0
  val differenceCents=if(newCode==null)-Store.moneyToCents(oldPrice) else Store.moneyToCents(newPrice)-Store.moneyToCents(oldPrice)
  // M1: la caja debe alcanzar para lo que se devuelve (caja - precio viejo + precio nuevo >= 0).
  val cashCents=Store.moneyToCents(Store.cashBalance(this))
  if(cashCents+differenceCents<0){msg("No hay efectivo suficiente en caja para devolver "+Store.moneyCents(-differenceCents)+". Caja disponible: "+Store.moneyCents(cashCents)+". La corrección no se registró.");correctionStage=0;return}
  // A8: cambio por producto más caro: se cobra la diferencia ANTES de cerrar la corrección.
  if(newCode!=null&&differenceCents>0){askDifferenceCollection(newCode,reason,damaged,differenceCents);return}
  finishTicketCorrection(newCode,reason,damaged,null)
 }
 private fun askDifferenceCollection(newCode:String,reason:String,damaged:Boolean,differenceCents:Long){
  val field=input("¿Cuánto te pagó el cliente? $",true)
  val dialog=AlertDialog.Builder(this).setTitle("COBRAR LA DIFERENCIA").setMessage("El producto nuevo cuesta "+Store.moneyCents(differenceCents)+" más. Cobra esa diferencia antes de cerrar la corrección y escribe cuánto te pagó el cliente.").setView(field).setPositiveButton("CONFIRMAR COBRO",null).setNegativeButton("CANCELAR"){_,_->clearScanState()}.create()
  dialog.setOnShowListener{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
   val received=parseAmount(field.text.toString())
   if(received==null||received<0){field.error="Escribe una cantidad válida";return@setOnClickListener}
   if(Store.moneyToCents(received)<differenceCents){field.error="Falta dinero: la diferencia es "+Store.moneyCents(differenceCents);return@setOnClickListener}
   dialog.dismiss();finishTicketCorrection(newCode,reason,damaged,received)
  }}
  dialog.show()
 }
 private fun finishTicketCorrection(newCode:String?,reason:String,damaged:Boolean,received:Double?){
  val sales=Store.sales(this);var original:JSONObject?=null
  for(i in 0 until sales.length()){val row=sales.optJSONObject(i)?:continue;if(row.optString("ticketId")==correctionTicketId&&row.optString("type","SALE")=="SALE"&&row.optString("code")==correctionOriginalCode){original=row;break}}
  val sold=original?:run{msg("No se pudo recuperar el producto original");correctionStage=0;return}
  val oldPrice=sold.optDouble("price");val products=Store.products(this)
  var oldProduct:JSONObject?=null;var newProduct:JSONObject?=null
  for(i in 0 until products.length()){val item=products.optJSONObject(i)?:continue;if(item.optString("code")==correctionOriginalCode)oldProduct=item;if(newCode!=null&&item.optString("code")==newCode)newProduct=item}
  if(newCode!=null&&(newProduct==null||newProduct!!.optInt("stock")<1)){msg("El producto nuevo no existe o no tiene existencia");correctionStage=0;return}
  // M5: si está dañado, el viejo NO regresa al stock y va a PRODUCTOS DAÑADOS, igual en ELIMINAR y en CAMBIAR.
  if(oldProduct!=null&&!damaged)oldProduct.put("stock",oldProduct.optInt("stock")+1)
  if(damaged){val prefs=getSharedPreferences("sene_ventas_local",0);val damagedList=try{JSONArray(prefs.getString("damaged_products","[]")?:"[]")}catch(_:Exception){JSONArray()};damagedList.put(JSONObject().put("code",correctionOriginalCode).put("name",sold.optString("name")).put("qty",1).put("price",oldPrice).put("time",stamp()).put("reason",reason).put("ticketId",correctionTicketId).put("worker",(Store.shift(this)?:JSONObject()).optString("worker")));prefs.edit().putString("damaged_products",damagedList.toString()).apply()}
  val now=System.currentTimeMillis();val time=stamp();val shift=Store.shift(this)?:JSONObject();val worker=shift.optString("worker");val employeeId=shift.optString("employeeId")
  val movements=ArrayList<JSONObject>()
  if(newProduct==null){
   movements.add(JSONObject().put("ts",now).put("time",time).put("ticketId",correctionTicketId).put("type","SALE_DELETE").put("sourceCode",correctionOriginalCode).put("code",correctionOriginalCode).put("name","DEVOLUCIÓN · "+sold.optString("name")).put("qty",1).put("price",oldPrice).put("subtotal",-oldPrice).put("reason",reason).put("worker",worker).put("employeeId",employeeId))
  }else{
   newProduct.put("stock",newProduct.optInt("stock")-1);val newPrice=newProduct.optDouble("price")
   movements.add(JSONObject().put("ts",now).put("time",time).put("ticketId",correctionTicketId).put("type","SALE_REPLACE_OLD").put("sourceCode",correctionOriginalCode).put("code",correctionOriginalCode).put("name","DEVOLUCIÓN · "+sold.optString("name")).put("qty",1).put("price",oldPrice).put("subtotal",-oldPrice).put("reason",reason).put("worker",worker).put("employeeId",employeeId))
   movements.add(JSONObject().put("ts",now).put("time",time).put("ticketId",correctionTicketId).put("type","SALE_REPLACE_NEW").put("sourceCode",correctionOriginalCode).put("code",newCode).put("name","CAMBIO POR · "+newProduct.optString("name")).put("qty",1).put("price",newPrice).put("subtotal",newPrice).put("reason",reason).put("worker",worker).put("employeeId",employeeId))
  }
  // M10: primero las ventas y luego el stock, con verificación del stock guardado.
  Store.addSales(this,movements)
  Store.saveProducts(this,products)
  val expectedStocks=HashMap<String,Int>()
  if(oldProduct!=null&&!damaged)expectedStocks[correctionOriginalCode]=oldProduct.optInt("stock")
  if(newProduct!=null)expectedStocks[newCode!!]=newProduct.optInt("stock")
  val reloaded=Store.products(this);var stockOk=true
  for((stockCode,expected) in expectedStocks){var found=false;for(i in 0 until reloaded.length()){val pr=reloaded.optJSONObject(i)?:continue;if(pr.optString("code")==stockCode){found=true;if(pr.optInt("stock")!=expected)stockOk=false;break}};if(!found)stockOk=false}
  if(!stockOk)Store.saveProducts(this,products)
  val difference=if(newProduct==null)-oldPrice else newProduct.optDouble("price")-oldPrice
  // F-06: la corrección viaja como V con cantidades negativas (mismo ticket
  // D): devuelve unidades al inventario y corrige el total en SeneAdmin.
  // Se emite ANTES que el PD del dañado para que el stock no se atasque en 0
  // (la V devuelve la unidad y el PD la baja a dañados; el neto es cero).
  val correctionItems=if(newProduct==null)listOf(correctionOriginalCode to -1)else listOf(correctionOriginalCode to -1,newCode!! to 1)
  SeneSync.emitSaleCorrection(this,correctionTicketId,correctionItems,difference,employeeId,shift.optString("shiftId"),now)
  if(damaged)SeneSync.emitDamaged(this,correctionOriginalCode,1,reason,correctionTicketId,employeeId)
  // A8: lo cobrado por la diferencia queda registrado como movimiento de caja.
  if(received!=null)Store.addMove(this,JSONObject().put("ts",now).put("time",time).put("type","CORRECTION_PAYMENT").put("amount",received).put("text","COBRO POR CAMBIO: recibido "+Store.money(received)+" por diferencia de "+Store.money(difference)+" · Ticket "+correctionTicketId).put("worker",worker).put("employeeId",employeeId))
  correctionStage=0;correctionTicketId="";correctionOriginalCode="";correctionAction=""
  // Refrescar la pantalla principal: la cuadrícula de productos muestra el
  // stock devuelto al inventario y el encabezado HOY ya no cuenta la venta
  // corregida. Sin esto la pantalla se quedaba con los datos de antes.
  draw()
  val changeBack=if(received!=null&&Store.moneyToCents(received)>Store.moneyToCents(difference))"\nCambio a dar: "+Store.money((received?:0.0)-difference) else ""
  val message=if(newProduct==null&&damaged)"Producto registrado en PRODUCTOS DAÑADOS. No regresó al inventario disponible. Devolver al cliente: "+Store.money(oldPrice) else if(newProduct==null)"Producto devuelto al inventario. Devolver al cliente: "+Store.money(oldPrice) else if(difference>0)"Cobrado: "+Store.money(received?:difference)+". Diferencia: "+Store.money(difference)+"."+changeBack+(if(damaged)"\nEl producto original quedó registrado en PRODUCTOS DAÑADOS." else "") else if(difference<0)"Devolver al cliente: "+Store.money(-difference)+(if(damaged)"\nEl producto original quedó registrado en PRODUCTOS DAÑADOS." else "") else "No hay diferencia de precio."+(if(damaged)" El producto original quedó registrado en PRODUCTOS DAÑADOS." else "")
  AlertDialog.Builder(this).setTitle("CORRECCIÓN REGISTRADA").setMessage(message+"\n\nInventario, caja y reporte actualizados.").setPositiveButton("ACEPTAR",null).show()
 }
 private fun showTicketBarcode(ticketId:String,total:Double,items:List<JSONObject>){
  try{
   val matrix=MultiFormatWriter().encode(ticketShortCode(ticketId),BarcodeFormat.CODE_128,560,180)
   val pixels=IntArray(560*180)
   for(y in 0 until 180)for(x in 0 until 560)pixels[y*560+x]=if(matrix.get(x,y))0xFF111111.toInt() else 0xFFFFFFFF.toInt()
   val bitmap=Bitmap.createBitmap(pixels,560,180,Bitmap.Config.ARGB_8888)
   val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER;setPadding(dp(16),dp(8),dp(16),dp(8))}
   panel.addView(TextView(this).apply{text="TICKET REGISTRADO";textSize=16f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(SENE_TEXT);gravity=Gravity.CENTER})
   panel.addView(TextView(this).apply{text="TOTAL: "+Store.money(total);textSize=20f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(0xFF168B45.toInt());gravity=Gravity.CENTER;setPadding(0,dp(8),0,dp(6))})
   panel.addView(ImageView(this).apply{setImageBitmap(bitmap);adjustViewBounds=true;scaleType=ImageView.ScaleType.FIT_CENTER})
   // L26 (auditoria 2026-12-07): la pantalla del ticket muestra el folio
   // completo como texto, igual que lo imprimen SPP y BLE.
   panel.addView(TextView(this).apply{text="FOLIO: "+ticketId;textSize=14f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(SENE_TEXT);gravity=Gravity.CENTER;setPadding(0,dp(6),0,0)})
   panel.addView(TextView(this).apply{text="Conserva este código de barras. Se necesita para corregir esta venta.";textSize=12f;setTextColor(SENE_MUTED);gravity=Gravity.CENTER;setPadding(0,dp(6),0,0)})
   AlertDialog.Builder(this).setTitle("COMPROBANTE SENE").setView(panel).setPositiveButton("CERRAR",null).setNeutralButton("IMPRIMIR TICKET"){_,_->
    if(getSharedPreferences("sene_ventas_local",0).getString("printer_address",null).isNullOrBlank())showPrinterSetup() else printReceiptIfConfigured(ticketId,total,items)
   }.show()
  }catch(e:Exception){msg("Venta guardada. No se pudo generar el código en pantalla: "+(e.message?:"error"))}
 }
 private fun showWorkday(){val shift=Store.shift(this)?:run{msg("No hay una jornada activa");return};val start=shift.optLong("startTs",0L);val hours=shift.optInt("workHours",configuredWorkHours(this));val end=shift.optLong("expectedEndTs",start+hours*3600000L);val remaining=(end-System.currentTimeMillis()).coerceAtLeast(0L);val h=remaining/3600000L;val m=(remaining%3600000L)/60000L;val text="TRABAJADOR: "+shift.optString("worker","-")+ "\nHORA DE ENTRADA: "+shift.optString("started","-")+"\nJORNADA: "+hours+" horas\nHORA PROGRAMADA DE SALIDA: "+shift.optString("expectedEnd",SimpleDateFormat("dd/MM/yyyy HH:mm:ss",Locale("es","MX")).format(Date(end)))+"\n"+if(remaining>0)"TIEMPO RESTANTE: "+String.format(Locale.US,"%02d h %02d min",h,m) else "JORNADA COMPLETADA. Ya puedes finalizar el turno.";AlertDialog.Builder(this).setTitle("MI JORNADA LABORAL").setMessage(text).setPositiveButton("ENTENDIDO",null).show()}
 private fun checkScheduledWorkdayEnd(){
  val shift=Store.shift(this)?:return
  val end=shift.optLong("expectedEndTs",shift.optLong("startTs",0L)+shift.optInt("workHours",configuredWorkHours(this))*3600000L)
  val now=System.currentTimeMillis()
  if(end<=0L||now<end||shift.optBoolean("finishPending",false))return
  val lastPrompt=shift.optLong("overtimePromptAt",0L)
  if(lastPrompt>0L&&now-lastPrompt<900000L)return
  showScheduledFinishPrompt(shift)
 }
 private fun showScheduledFinishPrompt(shift:JSONObject){
  if(overtimeDialog?.isShowing==true)return
  val dialog=AlertDialog.Builder(this)
   .setTitle("JORNADA LABORAL TERMINADA")
   .setMessage("Tu jornada laboral ha terminado. ¿Deseas finalizar el turno o tienes pendientes aún?")
   .setCancelable(false)
   .setPositiveButton("FINALIZAR TURNO",null)
   .setNegativeButton("TERMINAR PENDIENTES",null)
   .create()
  overtimeDialog=dialog
  dialog.setOnShowListener{
   dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
    val active=Store.shift(this)?:run{dialog.dismiss();return@setOnClickListener}
    val now=System.currentTimeMillis()
    val expected=active.optLong("expectedEndTs",active.optLong("startTs",0L)+active.optInt("workHours",configuredWorkHours(this))*3600000L)
    val worked=now-active.optLong("startTs",0L)
    val completed=active.optLong("startTs",0L)>0L&&worked>=expected-active.optLong("startTs",0L)
    active.put("closingType","SCHEDULED").put("closingBy","TRABAJADOR")
     .put("completedWorkday",completed).put("finishPending",true)
    Store.saveShift(this,active)
    closingInProgress=true
    dialog.dismiss()
    sendReport(true)
   }
   dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{
    val active=Store.shift(this)
    active?.put("overtimePromptAt",System.currentTimeMillis())?.let{Store.saveShift(this,it)}
    dialog.dismiss()
   }
  }
  dialog.setOnDismissListener{if(overtimeDialog===dialog)overtimeDialog=null}
  dialog.show()
 }
 private fun requestFinishWorkday(){
  val shift=Store.shift(this)?:return
  val start=shift.optLong("startTs",0L)
  val end=shift.optLong("expectedEndTs",start+shift.optInt("workHours",configuredWorkHours(this))*3600000L)
  if(System.currentTimeMillis()>=end){showScheduledFinishPrompt(shift);return}
  val left=end-System.currentTimeMillis()
  val hh=left/3600000L;val mm=(left%3600000L)/60000L
  AlertDialog.Builder(this).setTitle("FINALIZAR TURNO")
   .setMessage("Aún no puedes finalizar la jornada programada. Te faltan "+String.format(Locale.US,"%02d h %02d min",hh,mm)+". Si necesitas salir antes, usa CAMBIAR DE PERFIL e indica el motivo.")
   .setPositiveButton("ENTENDIDO",null)
   .setNeutralButton("CAMBIAR DE PERFIL"){_,_->requestEarlyProfileChange()}.show()
 }
 private fun requestEarlyProfileChange(){
  val shift=Store.shift(this)?:return
  val reason=input("Especifica el motivo obligatorio").apply{inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES}
  val dialog=AlertDialog.Builder(this).setTitle("CAMBIAR DE PERFIL")
   .setMessage("Al continuar se cerrará tu turno actual, se generará tu reporte y se guardará para enviarlo al servidor. Este cierre se reflejará en tu nómina.")
   .setView(reason).setPositiveButton("CONTINUAR",null).setNegativeButton("CANCELAR",null).create()
  dialog.setOnShowListener{dialog.getButton(-1).setOnClickListener{
   val why=reason.text.toString().trim()
   if(why.isBlank()){reason.error="El motivo es obligatorio";return@setOnClickListener}
   val now=System.currentTimeMillis()
   val expected=shift.optLong("expectedEndTs",shift.optLong("startTs",now)+shift.optInt("workHours",configuredWorkHours(this))*3600000L)
   shift.put("closingReason",why).put("closingType","EARLY_EXIT").put("closingBy","TRABAJADOR")
    .put("earlyExit",now<expected)
   Store.saveShift(this,shift)
   closingInProgress=true
   dialog.dismiss()
   sendReport(true)
  }}
  dialog.show()
 }
 private fun requestAdminForceClose(){
  val shift=Store.shift(this)?:run{msg("No hay un turno activo para cerrar.");return}
  val reason=input("Motivo obligatorio del cierre administrativo").apply{inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES}
  val dialog=AlertDialog.Builder(this).setTitle("FORZAR CIERRE DE TURNO")
   .setMessage("Trabajador activo: "+shift.optString("worker")+"\nEl cierre quedará identificado como realizado por el patrón y se reflejará en la nómina.")
   .setView(reason).setPositiveButton("CERRAR TURNO",null).setNegativeButton("CANCELAR",null).create()
  dialog.setOnShowListener{dialog.getButton(-1).setOnClickListener{
   val why=reason.text.toString().trim()
   if(why.isBlank()){reason.error="El motivo es obligatorio";return@setOnClickListener}
   val now=System.currentTimeMillis()
   val expected=shift.optLong("expectedEndTs",shift.optLong("startTs",now)+shift.optInt("workHours",configuredWorkHours(this))*3600000L)
   shift.put("closingReason",why).put("closingType","ADMIN_FORCED").put("closingBy","PATRÓN")
    .put("earlyExit",now<expected)
   Store.saveShift(this,shift)
   closingInProgress=true
   dialog.dismiss()
   sendReport(true)
  }}
  dialog.show()
 }
 private fun showMyTurnMenu(){
  val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))}
  val dialog=AlertDialog.Builder(this).setTitle("MI TURNO").setView(ScrollView(this).apply{addView(panel)}).setNegativeButton("CERRAR",null).create()
  fun option(title:String,description:String,action:()->Unit){
   val card=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(15),dp(13),dp(15),dp(13));background=rounded(0xFFFFFFFF.toInt(),16,SENE_BORDER);isClickable=true;isFocusable=true;elevation=dp(1).toFloat()}
   card.addView(TextView(this).apply{text=title;textSize=15f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(SENE_TEXT)})
   card.addView(TextView(this).apply{text=description;textSize=12f;setTextColor(SENE_MUTED);setPadding(0,dp(4),0,0)})
   panel.addView(card,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(9)})
   card.setOnClickListener{dialog.dismiss();action()}
  }
  option("SOLICITA","Registrar un consumo o solicitar un préstamo"){startActivity(Intent(this,PayrollRequestActivity::class.java))}
  option("MI NÓMINA","Consultar sueldo, descuentos e historial"){startActivity(Intent(this,PayrollEmployeeActivity::class.java))}
  option("MI JORNADA LABORAL","Consultar entrada, salida estimada y tiempo restante"){showWorkday()}
  option("CAMBIAR DE PERFIL","Cerrar tu turno antes de tiempo, indicar el motivo y avisar al patrón"){requestEarlyProfileChange()}
   option("CONTACTAR AL PATRÓN","Escribirle al patrón por WhatsApp"){openWhatsAppText(this,"")}
  dialog.show()
 }
 private fun showToolsMenu(){
  val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(10),dp(16),dp(12));setBackgroundColor(SENE_BG)}
  val scroll=ScrollView(this).apply{isFillViewport=true;addView(panel)}
  val dialog=AlertDialog.Builder(this).setTitle("HERRAMIENTAS SENE").setView(scroll).setNegativeButton("CERRAR",null).create()
  val items=listOf(
   Triple("🖨  CONECTE SU IMPRESORA","Configurar Bluetooth e imprimir un ticket de prueba",10),
   Triple("CORREGIR VENTA","Escanear ticket para cambiar o eliminar un producto",11),
   Triple("VENTAS DEL TURNO","Resumen de ventas, piezas y caja",0),
   Triple("AGREGAR INVENTARIO","Registrar mercancía recibida del proveedor",1),
   Triple("GASTOS A PROVEEDORES","Consultar pagos y salidas de caja",2),
   Triple("VER STOCK","Consultar existencias, precios y alertas",3),
   Triple("LOCALIZA UN PRODUCTO","Escanea un producto para ver en qué pasillo y estante está",13),
   Triple("PRODUCTOS DAÑADOS","Revisar devoluciones que no pueden volver a venderse",12),
   Triple("SOY PATRÓN / ADMINISTRADOR","Administrar inventario y configuración",4),
   Triple("GUARDAR REPORTE TXT","Exportar el reporte organizado",6)
  )
  for((label,description,action) in items){
   val card=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(13),dp(16),dp(13));background=rounded(0xFFFFFFFF.toInt(),16,SENE_BORDER);isClickable=true;isFocusable=true;elevation=dp(1).toFloat()}
   card.addView(TextView(this).apply{text=label;textSize=15f;setTextColor(SENE_TEXT);typeface=Typeface.create("sans-serif",Typeface.BOLD);letterSpacing=.025f})
   card.addView(TextView(this).apply{text=description;textSize=12f;setTextColor(SENE_MUTED);setPadding(0,dp(5),0,0)})
   val lp=LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(9);panel.addView(card,lp)
   card.setOnClickListener{dialog.dismiss();when(action){
    0->showCurrentSalesSummary()
    1->startActivity(Intent(this,AgregarInventarioActivity::class.java))
    2->showProviderExpenses()
    3->stock()
    4->pin{refreshAfterPatron=true;startActivity(Intent(this,PatronActivity::class.java))}
    6->saveReportToPhone()
    10->showPrinterSetup()
    11->beginTicketCorrection()
    12->showDamagedProducts()
    13->beginLocateProduct()
   }}
  }
  dialog.show()
 }
 private fun showCurrentSalesSummary(){
  val shift=Store.shift(this)?:JSONObject()
  val all=Store.sales(this)
  val today=day()
  val startTs=shift.optLong("startTs",0L)
  var dayTotalCents=0L;var shiftTotalCents=0L
  var dayUnits=0;var shiftUnits=0
  // Ventas netas por ticket: una corrección (eliminar o cambiar) no debe
  // seguir contando como venta ni como piezas. El dinero ya es neto porque
  // los renglones de corrección llevan subtotal negativo (la caja sí se
  // revierte: SALE_DELETE resta el precio, y en un cambio el neto es la
  // diferencia entre el nuevo y el original). Aquí se descuentan también
  // las unidades y los tickets: un producto eliminado ya no cuenta, y un
  // cambio por otro producto cuenta como una sola venta.
  val netSubtotal=HashMap<String,Long>()
  val netUnits=HashMap<String,Int>()
  val ticketDay=HashMap<String,String>()
  val ticketShiftTs=HashMap<String,Long>()
  val correctedQty2=HashMap<String,Int>()
  for(i in 0 until all.length()){
   val x=all.optJSONObject(i)?:continue
   val t=x.optString("type","SALE")
   if(t=="SALE_DELETE"||t=="SALE_REPLACE_OLD"){
    val key=x.optString("ticketId")+"|"+x.optString("sourceCode")
    correctedQty2[key]=(correctedQty2[key]?:0)+x.optInt("qty",1)
   }
  }
  for(i in 0 until all.length()){
   val x=all.optJSONObject(i)?:continue
   val tid=x.optString("ticketId")
   netSubtotal[tid]=(netSubtotal[tid]?:0L)+Store.moneyToCents(x.optDouble("subtotal",0.0))
   val t=x.optString("type","SALE")
   when(t){
    "SALE"->{
     val key=tid+"|"+x.optString("code")
     val remaining=x.optInt("qty",1)-(correctedQty2[key]?:0)
     if(remaining>0)netUnits[tid]=(netUnits[tid]?:0)+remaining
     if(!ticketDay.containsKey(tid))ticketDay[tid]=x.optString("time")
     if(!ticketShiftTs.containsKey(tid))ticketShiftTs[tid]=x.optLong("ts",0L)
    }
    "SALE_REPLACE_NEW"->netUnits[tid]=(netUnits[tid]?:0)+x.optInt("qty",1)
   }
  }
  val dayTickets=mutableSetOf<String>();val shiftTickets=mutableSetOf<String>()
  for((tid,net) in netSubtotal){
   val units=netUnits[tid]?:0
   if(ticketDay[tid]?.startsWith(today)==true){
    dayTotalCents+=net;dayUnits+=units
    if(units>0)dayTickets.add(tid)
   }
   if(startTs>0L&&(ticketShiftTs[tid]?:0L)>=startTs){
    shiftTotalCents+=net;shiftUnits+=units
    if(units>0)shiftTickets.add(tid)
   }
  }
  val opening=shift.optDouble("cash",0.0)
  val providerExpenses=Store.providerExpenses(this,startTs)
  // F-21: la caja estimada es la misma del cierre (Store.cashBalance);
  // antes se calculaba aquí a mano en Double y podía diferir un centavo.
  val estimated=Store.cashBalance(this)
  val report=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))}
  fun summaryLine(label:String,value:String,emphasis:Boolean=false){
   val line=TextView(this).apply{
    text=label+"\n"+value;textSize=if(emphasis)21f else 16f
    setTextColor(if(emphasis)GREEN_DARK else SENE_TEXT)
    typeface=Typeface.create("sans-serif",if(emphasis)Typeface.BOLD else Typeface.NORMAL)
    setPadding(dp(15),dp(12),dp(15),dp(12))
    background=rounded(if(emphasis)SENE_TINT else SENE_BG,14,SENE_BORDER)
    setLineSpacing(dp(3).toFloat(),1f)
   }
   val lp=LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(5);lp.bottomMargin=dp(5);report.addView(line,lp)
  }
  summaryLine("CAJA CON LA QUE EMPEZASTE",Store.money(opening))
  summaryLine("VENTAS DESDE QUE INICIASTE TURNO",Store.moneyCents(shiftTotalCents)+"\n"+shiftTickets.size+" ventas · "+shiftUnits+" piezas")
  summaryLine("PAGOS A PROVEEDORES",Store.money(providerExpenses))
  summaryLine("CAJA ACTUAL ESTIMADA",Store.money(estimated),true)
  summaryLine("VENTAS ACUMULADAS DEL DÍA",Store.moneyCents(dayTotalCents)+"\n"+dayTickets.size+" ventas · "+dayUnits+" piezas")
  report.addView(TextView(this).apply{
   text="La caja actual suma la caja inicial y las ventas del turno, y resta los pagos a proveedores y los préstamos entregados."
   textSize=12f;setTextColor(SENE_MUTED);setPadding(dp(5),dp(9),dp(5),dp(4))
  })
  AlertDialog.Builder(this).setTitle("VENTAS HASTA EL MOMENTO").setView(report)
   .setPositiveButton("CERRAR",null).show()
 }
 private fun showDamagedProducts(){val prefs=getSharedPreferences("sene_ventas_local",0);val items=try{JSONArray(prefs.getString("damaged_products","[]")?:"[]")}catch(_:Exception){JSONArray()};val lines=ArrayList<String>();for(i in 0 until items.length()){val x=items.optJSONObject(i)?:continue;lines.add(x.optString("time")+"\n"+x.optString("name")+" · Código: "+x.optString("code")+"\nCantidad: "+x.optInt("qty",1)+" · Motivo: "+x.optString("reason"))};AlertDialog.Builder(this).setTitle("PRODUCTOS DAÑADOS").setMessage(if(lines.isEmpty())"No hay productos dañados registrados." else lines.asReversed().joinToString("\n\n")).setPositiveButton("CERRAR",null).show()}
 private fun showProviderExpenses(){
  val shift=Store.shift(this)?:JSONObject()
  val start=shift.optLong("startTs",0L)
  val moves=Store.moves(this)
  val rows=mutableListOf<String>()
  var total=0.0
  for(i in 0 until moves.length()){
   val move=moves.optJSONObject(i)?:continue
   if(move.optString("type")!="PROVIDER_PAYMENT"||move.optLong("ts",0L)<start)continue
   val amount=move.optDouble("amount",0.0)
   total+=amount
   rows.add(move.optString("time")+"\n"+move.optString("supplier","Proveedor")+" · "+move.optString("text")+"\nPago: "+Store.money(amount))
  }
  val view=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))}
  view.addView(txt("TOTAL PAGADO EN ESTE TURNO\n"+Store.money(total),19f))
  view.addView(txt("CAJA ACTUAL ESTIMADA\n"+Store.money(Store.cashBalance(this)),21f))
  view.addView(txt(if(rows.isEmpty())"Aún no hay pagos a proveedores registrados en este turno." else rows.asReversed().joinToString("\n\n"),14f))
  AlertDialog.Builder(this).setTitle("GASTOS A PROVEEDORES").setView(view).setPositiveButton("CERRAR",null).show()
 }
 private fun draw(){
  val v=page("VENTAS"){showToolsMenu()}
  mesaAbierta=0
  // HOY: solo los tickets vendidos hoy, netos de correcciones. Un producto
  // eliminado o reemplazado ya no cuenta como venta; un cambio por otro
  // producto cuenta como una venta. Así la venta corregida no sigue
  // apareciendo en la pantalla principal.
  val sales=Store.sales(this);var sumCents=0L
  val todayTickets=HashSet<String>()
  for(i in 0 until sales.length()){val x=sales.optJSONObject(i)?:continue;if(x.optString("type","SALE")=="SALE"&&x.optString("time").startsWith(day()))todayTickets.add(x.optString("ticketId"))}
  val correctedQty=HashMap<String,Int>()
  for(i in 0 until sales.length()){val x=sales.optJSONObject(i)?:continue;val t=x.optString("type","SALE");if(t=="SALE_DELETE"||t=="SALE_REPLACE_OLD"){val key=x.optString("ticketId")+"|"+x.optString("sourceCode");correctedQty[key]=(correctedQty[key]?:0)+x.optInt("qty",1)}}
  // M27 (auditoria 2026-12-07): "HOY · N ventas" cuenta tickets distintos,
  // no renglones: un ticket con varios productos es una sola venta.
  val countedTickets=HashSet<String>()
  for(i in 0 until sales.length()){
   val x=sales.optJSONObject(i)?:continue;if(!todayTickets.contains(x.optString("ticketId")))continue
   sumCents+=Store.moneyToCents(x.optDouble("subtotal"))
   val t=x.optString("type","SALE")
   when(t){
    "SALE"->{val key=x.optString("ticketId")+"|"+x.optString("code");if(x.optInt("qty",1)-(correctedQty[key]?:0)>0)countedTickets.add(x.optString("ticketId"))}
    "SALE_REPLACE_NEW"->countedTickets.add(x.optString("ticketId"))
   }
  }
  val count=countedTickets.size
  v.addView(txt("HOY  ·  $count ventas     "+Store.moneyCents(sumCents),14f).apply{gravity=Gravity.CENTER})
  val linkButton=button("VINCULAR SENE VENTAS",false){startActivity(Intent(this,ActivationActivity::class.java))};v.addView(linkButton);hideLinkButtonWhenActive(this,linkButton)
  val scanRow=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
scanRow.addView(button("ESCANEAR PRODUCTO"){openScanner()},LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(8);topMargin=dp(7);bottomMargin=dp(7)})
scanRow.addView(button("VENTA LIBRE",false){showFreeSaleDialog()},LinearLayout.LayoutParams(0,-2,1f).apply{topMargin=dp(7);bottomMargin=dp(7)})
v.addView(scanRow)
v.addView(button("MESAS",false){showMesas()})
  code=input("Código de barras");v.addView(code)
  v.addView(button("AGREGAR AL TICKET",false){addCode(code.text.toString());code.setText("")})
  v.addView(TextView(this).apply{text="PRODUCTOS";textSize=20f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(SENE_TEXT);setPadding(dp(4),dp(14),dp(4),dp(6))})
  val searchBox=input("Buscar producto o escanear");searchBox.setText(searchQuery);searchBox.addTextChangedListener(object:android.text.TextWatcher{override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){};override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){searchQuery=s.toString();refreshGrid()};override fun afterTextChanged(s:android.text.Editable?){}});v.addView(searchBox)
  val chipsScroll=android.widget.HorizontalScrollView(this).apply{isHorizontalScrollBarEnabled=false};chipsRow=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;setPadding(dp(2),dp(4),dp(2),dp(4))};chipsScroll.addView(chipsRow);v.addView(chipsScroll)
  gridContainer=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL};v.addView(gridContainer)
  cartTitle=TextView(this).apply{text="CARRITO (0)";textSize=18f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(SENE_TEXT);setPadding(dp(4),dp(14),dp(4),dp(6))};v.addView(cartTitle)
  ticketView=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(12),dp(8),dp(12),dp(8));background=rounded(0xFFFFFFFF.toInt(),14,SENE_BORDER)};v.addView(ticketView)
  paid=input("¿Con cuánto te pagan?",true);v.addView(paid)
  totalView=txt("TOTAL: $0.00\nCambio: $0.00 | Falta: $0.00",22f);v.addView(totalView)
  paid.addTextChangedListener(object:android.text.TextWatcher{override fun beforeTextChanged(s:CharSequence?,a:Int,c:Int,d:Int){};override fun onTextChanged(s:CharSequence?,a:Int,b:Int,c:Int){refresh()};override fun afterTextChanged(s:android.text.Editable?) {}})
  sell=button("COBRAR",false){if(parseAmount(paid.text.toString())==null){paid.requestFocus();paid.background=rounded(0xFFFFF1F0.toInt(),14,0xFFE53935.toInt());paid.error="Introduce con cuánto te pagan";msg("Introduce con cuánto te pagan para continuar");return@button};sellTicket()};v.addView(sell)
  v.addView(button("CORRECCIÓN DE VENTA",false){beginTicketCorrection()})
  Protection.addBlindButton(this,v)
  countdownView=txt("",13f).apply{gravity=Gravity.CENTER;setTypeface(null,Typeface.BOLD);setPadding(dp(8),dp(9),dp(8),dp(9))};v.addView(countdownView)
  lastSyncView=txt("",12f).apply{gravity=Gravity.CENTER;setTextColor(SENE_MUTED);setPadding(dp(8),dp(2),dp(8),dp(9))};v.addView(lastSyncView)
  Store.shift(this)?.let{shift->
   val start=shift.optLong("startTs",0L);val end=shift.optLong("expectedEndTs",start+shift.optInt("workHours",configuredWorkHours(this))*3600000L)
   val info=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(15),dp(12),dp(15),dp(12));background=rounded(SENE_BG,15,SENE_BORDER)}
   info.addView(TextView(this).apply{text="COMENZASTE TU TURNO A";textSize=11f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(SENE_MUTED)})
   info.addView(TextView(this).apply{text=shift.optString("started","—");textSize=17f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(GREEN_DARK);setPadding(0,dp(3),0,dp(10))})
   info.addView(TextView(this).apply{text="DEBERÍAS SALIR A";textSize=11f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(SENE_MUTED)})
   info.addView(TextView(this).apply{text=shift.optString("expectedEnd",SimpleDateFormat("dd/MM/yyyy HH:mm:ss",Locale("es","MX")).format(Date(end)));textSize=17f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(0xFF16804A.toInt());setPadding(0,dp(3),0,0)})
   v.addView(info)
  }
  v.addView(powerButton("FINALIZAR TURNO"){requestFinishWorkday()})
  v.addView(button("MI TURNO",false){showMyTurnMenu()})
  display(v);refresh();refreshChips();refreshGrid();updateReportCountdown();sell.isEnabled=!due();installSeneAdvisor()
 }
private fun reviewScannedCodes(codes:ArrayList<String>){
  if(codes.isEmpty()){msg("No se escanearon productos");return}
  val products=Store.products(this)
  val list=LinearLayout(this).apply{orientation=1;setPadding(dp(16),dp(8),dp(16),dp(8))}
  val intro=TextView(this).apply{text="Compara cada renglón con los productos que el cliente dejó en el mostrador. Marca únicamente los que coincidan.";textSize=14f;setTextColor(SENE_TEXT);setPadding(0,0,0,dp(12))}
  list.addView(intro)
  val boxes=ArrayList<CheckBox>()
  for((index,codeValue) in codes.withIndex()){
   var productName:String?=null
   for(i in 0 until products.length()){val p=products.optJSONObject(i)?:continue;if(p.optString("code")==codeValue){productName=p.optString("name");break}}
   val label=if(productName!=null)productName+"  •  "+codeValue else "NO REGISTRADO  •  "+codeValue
   val cb=CheckBox(this).apply{text="${index+1}. $label";textSize=14f;setTextColor(if(productName!=null)SENE_TEXT else 0xFFB3261E.toInt());isChecked=false;setPadding(dp(4),dp(8),dp(4),dp(8))}
   boxes.add(cb);list.addView(cb)
   val divider=View(this).apply{setBackgroundColor(0xFFE2EAE4.toInt())}
   list.addView(divider,LinearLayout.LayoutParams(-1,dp(1)))
  }
  val scroll=ScrollView(this).apply{isFillViewport=true;isVerticalScrollBarEnabled=true;addView(list)}
  AlertDialog.Builder(this)
   .setTitle("Verificar productos (${codes.size})")
   .setView(scroll)
   .setPositiveButton("Agregar seleccionados"){_,_->
    var selected=0
    for(i in codes.indices){if(boxes[i].isChecked){selected++;if(mesaAbierta!=0)addCodeMesa(codes[i]) else addCode(codes[i])}}
    if(selected==0)msg("No seleccionaste productos verificados")
   }
   .setNegativeButton("Cancelar",null)
   .show()
 }
 private fun offerSupplierInventory(codeValue:String, productName:String?){
  val title=if(productName==null)"Producto no registrado" else "Producto sin existencia"
  val message=if(productName==null)
   "El código "+codeValue+" no está registrado. Si es un producto nuevo que llegó del proveedor, puedes darlo de alta y agregar la cantidad recibida."
   else
   productName+" no tiene existencia disponible. Si llegó mercancía del proveedor, puedes registrar únicamente la cantidad recibida."
  AlertDialog.Builder(this).setTitle(title).setMessage(message)
   .setPositiveButton("AGREGAR INVENTARIO"){_,_->
    startActivity(Intent(this,AgregarInventarioActivity::class.java).putExtra("prefill_code",codeValue))
   }.setNegativeButton("Cancelar",null).show()
 }
 private fun addCode(c:String){
  if(c.isBlank()){msg("Escribe o escanea un código");return}
  val p=Store.products(this)
  for(i in 0 until p.length()){
   val x=p.optJSONObject(i)?:continue
   if(x.optString("code")==c){
    if(x.optInt("stock")<=0){offerSupplierInventory(c,x.optString("name"));return}
    val current=ticket[c]?:0;if(current>=x.optInt("stock")){msg("No puedes agregar más unidades. Stock disponible: "+x.optInt("stock"));return};ticket[c]=current+1;refresh();refreshGrid();return
   }
  }
  offerSupplierInventory(c,null)
 }
// VENTA LIBRE: pide nombre y precio de un producto sin código y lo
// agrega al mismo ticket que los productos escaneados. El precio usa
// parseAmount, como el resto de la app: punto o coma como separador
// (100, 100.50 y 100.05 válidos; "100,500" se rechaza). No descuenta
// inventario: solo suma al total de la venta y a la caja.
private fun showFreeSaleDialog(){
 val nameField=input("Nombre del producto")
 val priceField=input("Precio $",true)
 val layout=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))}
 layout.addView(nameField);layout.addView(priceField)
 val dialog=AlertDialog.Builder(this).setTitle("VENTA LIBRE").setMessage("Producto sin código de barras. Escribe el nombre y el precio; se agrega al mismo ticket.").setView(layout)
  .setPositiveButton("AGREGAR",null).setNegativeButton("CANCELAR",null).create()
 dialog.setOnShowListener{
  dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
   val name=nameField.text.toString().trim()
   if(name.isBlank()){nameField.error="Escribe el nombre del producto";return@setOnClickListener}
   val price=parseAmount(priceField.text.toString())
   if(price==null||price<=0){priceField.error="Escribe un precio válido";return@setOnClickListener}
   if(mesaAbierta!=0){
    mesaLines.put(JSONObject().put("code","").put("name",name).put("qty",1).put("price",price).put("freeSale",true))
    guardarMesa();dialog.dismiss();refreshMesa();msg("Venta libre agregada a la Mesa $mesaAbierta: "+name)
   }else{
    freeSaleCounter++
    freeSaleItems.add(FreeSaleItem("LIBRE-"+freeSaleCounter,name,Store.moneyToCents(price)))
    dialog.dismiss();refresh();msg("Venta libre agregada al ticket: "+name)
   }
  }
 }
 dialog.show()
}
// MESAS: lista de mesas (Mesa 1..10). Cada mesa muestra LIBRE u OCUPADA
// con su total. Al tocar una mesa se abre su comanda.
private fun showMesas(){
 val mesas=Store.mesas(this)
 val list=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))}
 val dialog=AlertDialog.Builder(this).setTitle("MESAS").setView(ScrollView(this).apply{addView(list)}).setNegativeButton("CERRAR",null).create()
 for(i in 0 until mesas.length()){
  val mesa=mesas.optJSONObject(i)?:continue
  val id=mesa.optInt("id",i+1)
  val lines=mesa.optJSONArray("lines")?:JSONArray()
  var totalCents=0L
  for(j in 0 until lines.length()){
   val l=lines.optJSONObject(j)?:continue
   totalCents+=Store.moneyToCents(l.optDouble("price",0.0)*l.optInt("qty",1))
  }
  val ocupada=lines.length()>0
  val estado=if(ocupada)"OCUPADA · "+Store.moneyCents(totalCents) else "LIBRE"
  val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(15),dp(13),dp(15),dp(13));background=rounded(0xFFFFFFFF.toInt(),14,SENE_BORDER);isClickable=true;isFocusable=true}
  row.addView(TextView(this).apply{text="Mesa $id";textSize=17f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(SENE_TEXT)},LinearLayout.LayoutParams(0,-2,1f))
  row.addView(TextView(this).apply{text=estado;textSize=15f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(if(ocupada)0xFFB3261E.toInt() else GREEN_DARK)})
  list.addView(row,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(9)})
  row.setOnClickListener{dialog.dismiss();abrirMesa(id)}
 }
 dialog.show()
}

// MESAS: abre la comanda de una mesa. Carga sus renglones guardados.
private fun abrirMesa(id:Int){
 mesaAbierta=id
 mesaLines=JSONArray()
 val mesas=Store.mesas(this)
 for(i in 0 until mesas.length()){
  val mesa=mesas.optJSONObject(i)?:continue
  if(mesa.optInt("id")==id){
   val lines=mesa.optJSONArray("lines")?:JSONArray()
   for(j in 0 until lines.length())mesaLines.put(lines.optJSONObject(j)?:continue)
   break
  }
 }
 drawMesa(id)
}

// MESAS: guarda los renglones de la mesa abierta en el teléfono.
private fun guardarMesa(){
 if(mesaAbierta==0)return
 val mesas=Store.mesas(this)
 for(i in 0 until mesas.length()){
  val mesa=mesas.optJSONObject(i)?:continue
  if(mesa.optInt("id")==mesaAbierta){mesa.put("lines",mesaLines);break}
 }
 Store.saveMesas(this,mesas)
}

// MESAS: mesas con comanda (ocupadas), para avisar al cerrar el turno.
private fun mesasOcupadas():List<Int>{
 val ocupadas=ArrayList<Int>()
 val mesas=Store.mesas(this)
 for(i in 0 until mesas.length()){
  val mesa=mesas.optJSONObject(i)?:continue
  if((mesa.optJSONArray("lines")?:JSONArray()).length()>0)ocupadas.add(mesa.optInt("id",i+1))
 }
 return ocupadas
}

// MESAS: pantalla de la comanda de una mesa. Se agregan productos
// escaneando o con VENTA LIBRE, igual que en el ticket normal. Cada
// renglón se quita con −. COBRAR crea una venta normal y libera la mesa.
private fun drawMesa(mesaId:Int){
 val v=page("Mesa $mesaId")
 val scanRow=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
 scanRow.addView(button("ESCANEAR PRODUCTO"){openScanner()},LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(8);topMargin=dp(7);bottomMargin=dp(7)})
 scanRow.addView(button("VENTA LIBRE",false){showFreeSaleDialog()},LinearLayout.LayoutParams(0,-2,1f).apply{topMargin=dp(7);bottomMargin=dp(7)})
 v.addView(scanRow)
 mesaCode=input("Código de barras");v.addView(mesaCode)
 v.addView(button("AGREGAR A LA COMANDA",false){addCodeMesa(mesaCode.text.toString());mesaCode.setText("")})
 mesaCartTitle=TextView(this).apply{text="COMANDA (0)";textSize=18f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(SENE_TEXT);setPadding(dp(4),dp(14),dp(4),dp(6))};v.addView(mesaCartTitle)
 mesaTicketView=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(12),dp(8),dp(12),dp(8));background=rounded(0xFFFFFFFF.toInt(),14,SENE_BORDER)};v.addView(mesaTicketView)
 mesaPaid=input("¿Con cuánto te pagan?",true);v.addView(mesaPaid)
 mesaTotalView=txt("TOTAL: $0.00\nCambio: $0.00 | Falta: $0.00",22f);v.addView(mesaTotalView)
 mesaPaid.addTextChangedListener(object:android.text.TextWatcher{override fun beforeTextChanged(s:CharSequence?,a:Int,c:Int,d:Int){};override fun onTextChanged(s:CharSequence?,a:Int,b:Int,c:Int){refreshMesa()};override fun afterTextChanged(s:android.text.Editable?) {}})
 mesaSell=button("COBRAR",false){if(parseAmount(mesaPaid.text.toString())==null){mesaPaid.requestFocus();mesaPaid.background=rounded(0xFFFFF1F0.toInt(),14,0xFFE53935.toInt());mesaPaid.error="Introduce con cuánto te pagan";msg("Introduce con cuánto te pagan para continuar");return@button};cobrarMesa()};v.addView(mesaSell)
 v.addView(button("VOLVER",false){mesaAbierta=0;draw()})
 display(v);refreshMesa()
}

// MESAS: dibuja los renglones de la comanda, el total y el botón COBRAR.
private fun refreshMesa(){
 if(!::mesaTicketView.isInitialized)return
 mesaTicketView.removeAllViews()
 if(mesaLines.length()==0)mesaTicketView.addView(TextView(this).apply{text="Comanda vacía";textSize=16f;setTextColor(SENE_MUTED);setPadding(dp(8),dp(8),dp(8),dp(8))})
 var totalCents=0L
 var count=0
 for(idx in 0 until mesaLines.length()){
  val l=mesaLines.optJSONObject(idx)?:continue
  val price=l.optDouble("price",0.0);val qty=l.optInt("qty",1)
  totalCents+=Store.moneyToCents(price*qty);count+=qty
  val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(4),dp(6),dp(4),dp(6))}
  val label=if(l.optBoolean("freeSale",false))l.optString("name")+"\n"+Store.money(price)+" (venta libre)" else l.optString("name")+"\n"+Store.money(price)+" c/u"
  row.addView(TextView(this).apply{text=label;textSize=13f;setTextColor(SENE_TEXT)},LinearLayout.LayoutParams(0,-2,1f))
  val minus=Button(this).apply{text="−";textSize=18f;minWidth=dp(42);setOnClickListener{
   val n=l.optInt("qty",1)-1
   if(n<=0)mesaLines.remove(idx) else l.put("qty",n)
   guardarMesa();refreshMesa()
  }};row.addView(minus)
  row.addView(TextView(this).apply{text=qty.toString();textSize=16f;gravity=Gravity.CENTER;setTextColor(SENE_TEXT);setPadding(dp(8),0,dp(8),0)})
  mesaTicketView.addView(row)
  mesaTicketView.addView(View(this).apply{setBackgroundColor(SENE_BORDER)},LinearLayout.LayoutParams(-1,dp(1)))
 }
 val entered=parseAmount(mesaPaid.text.toString());val enteredCents=entered?.let{Store.moneyToCents(it)};val diffCents=(enteredCents?:0L)-totalCents
 mesaTotalView.text="TOTAL: "+Store.moneyCents(totalCents)+"\n"+if(diffCents>=0)"Cambio a dar: "+Store.moneyCents(diffCents) else "Falta: "+Store.moneyCents(-diffCents)
 if(::mesaSell.isInitialized){
  val ready=enteredCents!=null&&enteredCents>=totalCents&&totalCents>0L&&!due()
  mesaSell.text="COBRAR";mesaSell.background=if(ready)rounded(GREEN_MAIN,14)else rounded(0xFF9E9E9E.toInt(),14);mesaSell.setTextColor(0xFFFFFFFF.toInt());mesaSell.isEnabled=!due();mesaSell.alpha=if(due())0.45f else 1f
 }
 if(::mesaPaid.isInitialized&&entered!=null)mesaPaid.background=rounded(0xFFFFFFFF.toInt(),14,SENE_BORDER)
 if(::mesaCartTitle.isInitialized)mesaCartTitle.text="COMANDA ("+count+")"
}

// MESAS: agrega un producto escaneado a la comanda. No descuenta
// inventario todavía; solo revisa que haya existencia suficiente.
private fun addCodeMesa(c:String){
 if(c.isBlank()){msg("Escribe o escanea un código");return}
 val p=Store.products(this)
 for(i in 0 until p.length()){
  val x=p.optJSONObject(i)?:continue
  if(x.optString("code")==c){
   if(x.optInt("stock")<=0){offerSupplierInventory(c,x.optString("name"));return}
   var current=0
   var existing:JSONObject?=null
   for(j in 0 until mesaLines.length()){
    val l=mesaLines.optJSONObject(j)?:continue
    if(!l.optBoolean("freeSale",false)&&l.optString("code")==c){existing=l;current=l.optInt("qty",1);break}
   }
   if(current>=x.optInt("stock")){msg("No puedes agregar más unidades. Stock disponible: "+x.optInt("stock"));return}
   if(existing!=null)existing.put("qty",current+1)
   else mesaLines.put(JSONObject().put("code",c).put("name",x.optString("name")).put("qty",1).put("price",x.optDouble("price")).put("freeSale",false))
   guardarMesa();refreshMesa();return
  }
 }
 offerSupplierInventory(c,null)
}

// MESAS: cobra la comanda. Crea una venta normal con su folio y su
// ticket, descuenta el inventario como una venta normal y libera la mesa.
private fun cobrarMesa(){
 if(due()){showReportAlert();return}
 if(mesaLines.length()==0){msg("Comanda vacía. Escanea un producto o agrega una venta libre.");return}
 val products=Store.products(this);val list=mutableListOf<Pair<JSONObject,Int>>()
 var totalCents=0L
 for(idx in 0 until mesaLines.length()){
  val l=mesaLines.optJSONObject(idx)?:continue
  totalCents+=Store.moneyToCents(l.optDouble("price",0.0)*l.optInt("qty",1))
  if(l.optBoolean("freeSale",false))continue
  var found:JSONObject?=null
  for(i in 0 until products.length()){val item=products.optJSONObject(i);if(item?.optString("code")==l.optString("code")){found=item;break}}
  if(found==null){msg("Producto no encontrado: "+l.optString("code"));return}
  if(found.optInt("stock")<l.optInt("qty",1)){msg("Stock insuficiente: "+found.optString("name")+". Quedan "+found.optInt("stock"));return}
  list.add(found to l.optInt("qty",1))
 }
 val total=totalCents/100.0
 val payment=parseAmount(mesaPaid.text.toString())?:0.0
 if(payment<total){msg("Falta dinero");return}
 val change=payment-total;val availableCash=Store.cashBalance(this)
 if(Store.moneyToCents(change)>Store.moneyToCents(availableCash)){AlertDialog.Builder(this).setTitle("NO HAY CAMBIO SUFICIENTE").setMessage("No tienes efectivo suficiente para entregar el cambio.\n\nCambio que debes entregar: "+Store.money(change)+"\nEfectivo disponible en caja: "+Store.money(availableCash)+"\n\nInforma al cliente: «Disculpe, por el momento no tengo cambio suficiente».\n\nLa venta no se realizará.").setPositiveButton("ACEPTAR",null).show();return}
 val shift=Store.shift(this)?:JSONObject();val saleTime=stamp();val saleTs=System.currentTimeMillis()
 val ticketId="SENE-TICKET:"+UUID.randomUUID().toString();val saleItems=ArrayList<JSONObject>()
 for((item,quantity) in list){
  item.put("stock",item.optInt("stock")-quantity)
  saleItems.add(JSONObject().put("ts",saleTs).put("time",saleTime).put("ticketId",ticketId)
   .put("code",item.optString("code")).put("name",item.optString("name")).put("qty",quantity)
   .put("price",item.optDouble("price")).put("subtotal",Store.moneyToCents(item.optDouble("price")*quantity)/100.0)
   .put("worker",shift.optString("worker")).put("employeeId",shift.optString("employeeId")).put("type","SALE"))
 }
 for(idx in 0 until mesaLines.length()){
  val l=mesaLines.optJSONObject(idx)?:continue
  if(!l.optBoolean("freeSale",false))continue
  saleItems.add(JSONObject().put("ts",saleTs).put("time",saleTime).put("ticketId",ticketId)
   .put("code","").put("name",l.optString("name")).put("qty",1)
   .put("price",l.optDouble("price")).put("subtotal",Store.moneyToCents(l.optDouble("price"))/100.0)
   .put("worker",shift.optString("worker")).put("employeeId",shift.optString("employeeId")).put("type","SALE")
   .put("freeSale",true))
 }
 Store.addSales(this,saleItems)
 Store.saveProducts(this,products)
 val reloadedProducts=Store.products(this);var stockOk=true
 for((soldItem,soldQty) in list){var found=false;for(i in 0 until reloadedProducts.length()){val pr=reloadedProducts.optJSONObject(i)?:continue;if(pr.optString("code")==soldItem.optString("code")){found=true;if(pr.optInt("stock")!=soldItem.optInt("stock"))stockOk=false;break}};if(!found)stockOk=false}
 if(!stockOk)Store.saveProducts(this,products)
 SeneSync.emitSale(this,ticketId,list.map{it.first.optString("code") to it.second},total,shift.optString("employeeId"),shift.optString("shiftId"),saleTs)
 val units=list.sumOf{it.second}+saleItems.count{it.optBoolean("freeSale",false)}
 mesaLines=JSONArray();guardarMesa()
 val mesaCobrada=mesaAbierta;mesaAbierta=0
 showTicketBarcode(ticketId,total,saleItems)
 msg("Mesa $mesaCobrada cobrada: "+units+" piezas | Total "+Store.money(total)+" | Cambio "+Store.money(change))
 draw()
}
 private fun refresh(){if(!::ticketView.isInitialized)return;val p=Store.products(this);ticketView.removeAllViews();val ticketPairs=ArrayList<Pair<Double,Int>>();if(ticket.isEmpty()&&freeSaleItems.isEmpty())ticketView.addView(TextView(this).apply{text="Ticket vacío";textSize=16f;setTextColor(SENE_MUTED);setPadding(dp(8),dp(8),dp(8),dp(8))});for((c,q) in ticket.toMap()){var product:JSONObject?=null;for(i in 0 until p.length()){val x=p.optJSONObject(i)?:continue;if(x.optString("code")==c){product=x;break}};val x=product?:continue;ticketPairs.add(x.optDouble("price") to q);val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(4),dp(6),dp(4),dp(6))};val name=TextView(this).apply{text=x.optString("name")+"\n"+Store.money(x.optDouble("price"))+" c/u";textSize=13f;setTextColor(SENE_TEXT)};row.addView(name,LinearLayout.LayoutParams(0,-2,1f));val minus=Button(this).apply{text="−";textSize=18f;minWidth=dp(42);setOnClickListener{val n=(ticket[c]?:0)-1;if(n<=0)ticket.remove(c)else ticket[c]=n;refresh();refreshGrid()}};row.addView(minus);row.addView(TextView(this).apply{text=q.toString();textSize=16f;gravity=Gravity.CENTER;setTextColor(SENE_TEXT);setPadding(dp(8),0,dp(8),0)});val plus=Button(this).apply{text="+";textSize=18f;minWidth=dp(42);setOnClickListener{val current=ticket[c]?:0;val stock=x.optInt("stock");if(current>=stock)msg("No puedes agregar más unidades. Stock disponible: $stock")else{ticket[c]=current+1;refresh();refreshGrid()}}};row.addView(plus);ticketView.addView(row);ticketView.addView(View(this).apply{setBackgroundColor(SENE_BORDER)},LinearLayout.LayoutParams(-1,dp(1)))};for(item in freeSaleItems){ticketPairs.add(item.priceCents/100.0 to 1);val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(4),dp(6),dp(4),dp(6))};val name=TextView(this).apply{text=item.name+"\n"+Store.moneyCents(item.priceCents)+" (venta libre)";textSize=13f;setTextColor(SENE_TEXT)};row.addView(name,LinearLayout.LayoutParams(0,-2,1f));val minus=Button(this).apply{text="−";textSize=18f;minWidth=dp(42);setOnClickListener{freeSaleItems.remove(item);refresh()}};row.addView(minus);row.addView(TextView(this).apply{text="1";textSize=16f;gravity=Gravity.CENTER;setTextColor(SENE_TEXT);setPadding(dp(8),0,dp(8),0)});ticketView.addView(row);ticketView.addView(View(this).apply{setBackgroundColor(SENE_BORDER)},LinearLayout.LayoutParams(-1,dp(1)))};val totalCents=ticketTotalCents(ticketPairs);val entered=parseAmount(paid.text.toString());val enteredCents=entered?.let{Store.moneyToCents(it)};val diffCents=(enteredCents?:0L)-totalCents;totalView.text="TOTAL: "+Store.moneyCents(totalCents)+"\n"+if(diffCents>=0)"Cambio a dar: "+Store.moneyCents(diffCents) else "Falta: "+Store.moneyCents(-diffCents);if(::sell.isInitialized){val ready=enteredCents!=null&&enteredCents>=totalCents&&totalCents>0L&&!due();sell.text="COBRAR";sell.background=if(ready)rounded(GREEN_MAIN,14)else rounded(0xFF9E9E9E.toInt(),14);sell.setTextColor(0xFFFFFFFF.toInt());sell.isEnabled=!due();sell.alpha=if(due())0.45f else 1f};if(::paid.isInitialized&&entered!=null)paid.background=rounded(0xFFFFFFFF.toInt(),14,SENE_BORDER);if(::cartTitle.isInitialized)cartTitle.text="CARRITO ("+(ticket.values.sum()+freeSaleItems.size)+")"}

 private fun refreshChips(){
  if(!::chipsRow.isInitialized)return
  chipsRow.removeAllViews()
  val categories=mutableListOf<String>()
  val products=Store.products(this)
  for(i in 0 until products.length()){val c=products.optJSONObject(i)?.optString("category")?.trim().orEmpty();if(c.isNotBlank()&&!categories.contains(c))categories.add(c)}
  val ordered=listOf("Todos")+categories.sorted()
  for(cat in ordered){
   val selected=cat==selectedCategory
   val b=Button(this).apply{text=cat;textSize=14f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(if(selected)-1 else SENE_TEXT);background=if(selected)rounded(GREEN_MAIN,20)else rounded(0xFFFFFFFF.toInt(),20,SENE_BORDER);setPadding(dp(16),dp(8),dp(16),dp(8));setOnClickListener{selectedCategory=cat;refreshChips();refreshGrid()}}
   chipsRow.addView(b,LinearLayout.LayoutParams(-2,-2).apply{marginEnd=dp(8)})
  }
 }
 private fun refreshGrid(){
  if(!::gridContainer.isInitialized)return
  gridContainer.removeAllViews()
  val products=Store.products(this)
  val filtered=ArrayList<JSONObject>()
  for(i in 0 until products.length()){
   val x=products.optJSONObject(i)?:continue
   if(selectedCategory!="Todos"&&x.optString("category")!=selectedCategory)continue
   if(searchQuery.isNotBlank()){
    val q=searchQuery.trim().lowercase()
    if(!x.optString("name").lowercase().contains(q)&&!x.optString("code").lowercase().contains(q))continue
   }
   filtered.add(x)
  }
  if(filtered.isEmpty()){
   gridContainer.addView(TextView(this).apply{text=if(products.length()==0)"Sin productos registrados" else "Sin productos en esta búsqueda";textSize=15f;setTextColor(SENE_MUTED);gravity=Gravity.CENTER;setPadding(dp(8),dp(16),dp(8),dp(16))})
   return
  }
  var row:LinearLayout?=null
  for((index,item) in filtered.withIndex()){
   if(index%2==0){row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL};gridContainer.addView(row,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(9)})}
   row!!.addView(productCard(item),LinearLayout.LayoutParams(0,-2,1f).apply{if(index%2==0)marginEnd=dp(5) else marginStart=dp(5)})
  }
 }
 private fun productCard(item:JSONObject):LinearLayout{
  val card=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(12),dp(12),dp(12),dp(12));background=GradientDrawable().apply{setColor(0xFFFFFFFF.toInt());cornerRadius=dp(14).toFloat();setStroke(dp(1),SENE_BORDER)}}
  val stock=item.optInt("stock")
  card.addView(TextView(this).apply{text=item.optString("name").take(1).uppercase();textSize=20f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(GREEN_DARK);gravity=Gravity.CENTER;background=rounded(SENE_TINT,40);setPadding(dp(8),dp(10),dp(8),dp(10))})
  card.addView(TextView(this).apply{text=item.optString("name");textSize=14f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(SENE_TEXT);setPadding(0,dp(8),0,dp(2));maxLines=2})
  card.addView(TextView(this).apply{text=Store.money(item.optDouble("price"));textSize=16f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(GREEN_MAIN);setPadding(0,0,0,dp(2))})
  card.addView(TextView(this).apply{text=if(stock>0)"Stock: $stock" else "Sin existencia";textSize=12f;setTextColor(if(stock>0)SENE_MUTED else 0xFFB3261E.toInt());setPadding(0,0,0,dp(8))})
  card.addView(Button(this).apply{text="+";textSize=20f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(-1);background=rounded(GREEN_MAIN,12);setOnClickListener{addCode(item.optString("code"))}},LinearLayout.LayoutParams(-1,-2))
  return card
 }
 private fun sellTicket(){
  if(due()){showReportAlert();return}
  if(ticket.isEmpty()&&freeSaleItems.isEmpty()){msg("Ticket vacío. Escanea un producto o agrega una venta libre.");return}
  val products=Store.products(this);val list=mutableListOf<Pair<JSONObject,Int>>()
  for((productCode,quantity) in ticket){
   var found:JSONObject?=null
   for(i in 0 until products.length()){val item=products.optJSONObject(i);if(item?.optString("code")==productCode){found=item;break}}
   if(found==null){msg("Producto no encontrado: "+productCode);return}
   if(found.optInt("stock")<quantity){msg("Stock insuficiente: "+found.optString("name")+". Quedan "+found.optInt("stock"));return}
   list.add(found to quantity)
  }
  // F-11: el total se suma en centavos enteros (ver ticketTotalCents).
  val total=(ticketTotalCents(list.map{it.first.optDouble("price") to it.second})+freeSaleItems.sumOf{it.priceCents})/100.0
  val payment=parseAmount(paid.text.toString())?:0.0
  if(payment<total){msg("Falta dinero");return}
  val change=payment-total;val availableCash=Store.cashBalance(this)
  if(Store.moneyToCents(change)>Store.moneyToCents(availableCash)){AlertDialog.Builder(this).setTitle("NO HAY CAMBIO SUFICIENTE").setMessage("No tienes efectivo suficiente para entregar el cambio.\n\nCambio que debes entregar: "+Store.money(change)+"\nEfectivo disponible en caja: "+Store.money(availableCash)+"\n\nInforma al cliente: «Disculpe, por el momento no tengo cambio suficiente».\n\nLa venta no se realizará.").setPositiveButton("ACEPTAR",null).show();return}
  val shift=Store.shift(this)?:JSONObject();val saleTime=stamp();val saleTs=System.currentTimeMillis()
  val ticketId="SENE-TICKET:"+UUID.randomUUID().toString();val saleItems=ArrayList<JSONObject>()
  for((item,quantity) in list){
   item.put("stock",item.optInt("stock")-quantity)
   saleItems.add(JSONObject().put("ts",saleTs).put("time",saleTime).put("ticketId",ticketId)
    .put("code",item.optString("code")).put("name",item.optString("name")).put("qty",quantity)
    .put("price",item.optDouble("price")).put("subtotal",Store.moneyToCents(item.optDouble("price")*quantity)/100.0)
    .put("worker",shift.optString("worker")).put("employeeId",shift.optString("employeeId")).put("type","SALE"))
  }
  // VENTA LIBRE: se guarda como renglón de la misma venta, con su nombre
  // y precio, marcado como sin código (code vacío + freeSale). No toca el
  // inventario: no es un producto guardado.
  for(item in freeSaleItems){
   saleItems.add(JSONObject().put("ts",saleTs).put("time",saleTime).put("ticketId",ticketId)
    .put("code","").put("name",item.name).put("qty",1)
    .put("price",item.priceCents/100.0).put("subtotal",item.priceCents/100.0)
    .put("worker",shift.optString("worker")).put("employeeId",shift.optString("employeeId")).put("type","SALE")
    .put("freeSale",true))
  }
  // M10: primero las ventas y luego el stock, con verificación del stock guardado.
  Store.addSales(this,saleItems)
  Store.saveProducts(this,products)
  val reloadedProducts=Store.products(this);var stockOk=true
  for((soldItem,soldQty) in list){var found=false;for(i in 0 until reloadedProducts.length()){val pr=reloadedProducts.optJSONObject(i)?:continue;if(pr.optString("code")==soldItem.optString("code")){found=true;if(pr.optInt("stock")!=soldItem.optInt("stock"))stockOk=false;break}};if(!found)stockOk=false}
  if(!stockOk)Store.saveProducts(this,products)
  // VENTA LIBRE: no viaja en P (no tiene código ni mueve inventario),
  // pero su monto ya va en TOT, que es el total de la venta.
  SeneSync.emitSale(this,ticketId,list.map{it.first.optString("code") to it.second},total,shift.optString("employeeId"),shift.optString("shiftId"),saleTs)
  val units=list.sumOf{it.second}+freeSaleItems.size
  ticket.clear();freeSaleItems.clear();paid.setText("")
  showTicketBarcode(ticketId,total,saleItems)
  msg("Venta guardada: "+units+" piezas | Total "+Store.money(total)+" | Cambio "+Store.money(change))
  draw()
 }
 private fun sendReport(final:Boolean){
  // MESAS: si se cierra el turno con mesas ocupadas, avisar. Las comandas
  // se quedan guardadas; el cierre no las borra.
  if(final&&!mesasAvisoConfirmado){
   val ocupadas=mesasOcupadas()
   if(ocupadas.isNotEmpty()){
    AlertDialog.Builder(this).setTitle("HAY MESAS OCUPADAS")
     .setMessage("Hay "+ocupadas.size+" mesa(s) ocupada(s): "+ocupadas.joinToString(", ") { "Mesa $it" }+".\n\nSi cierras el turno, las comandas se quedan guardadas y se pueden cobrar después.")
     .setPositiveButton("CERRAR ASÍ"){_,_->mesasAvisoConfirmado=true;sendReport(true)}
     .setNegativeButton("REVISAR MESAS",null).show()
    return
   }
  }
  mesasAvisoConfirmado=false
  // Al cerrar el turno se pregunta cuánto efectivo hay en caja, para
  // mandarlo en el cierre y compararlo con lo esperado.
  if(final){
   val active=Store.shift(this)
   // B9: un contado guardado de un cierre anterior que no se completó es viejo: se descarta y se vuelve a preguntar.
   if(active!=null&&active.has("countedCash")){active.remove("countedCash");Store.saveShift(this,active)}
   if(active!=null&&pendingCountedCash==null){
    val cashField=input("¿Cuánto efectivo hay en caja? $",true)
    val dialog=AlertDialog.Builder(this).setTitle("EFECTIVO EN CAJA").setMessage("Cuenta el efectivo que hay en caja y escribe la cantidad. Se compara con lo esperado y se manda en el cierre.").setView(cashField).setPositiveButton("CONTINUAR",null).setNegativeButton("CANCELAR"){_,_->clearPendingClose()}.create()
    dialog.setOnCancelListener{clearPendingClose()}
    dialog.setOnShowListener{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
     val amount=parseAmount(cashField.text.toString())
     if(amount==null||amount<0){cashField.error="Escribe una cantidad válida";return@setOnClickListener}
     // M2: contado contra esperado, en centavos; si hay descuadre se pide confirmar antes de cerrar.
     val expectedCents=Store.moneyToCents(Store.cashBalance(this))
     val countedCents=Store.moneyToCents(amount)
     val diffCents=countedCents-expectedCents
     if(diffCents!=0L){
      val diffText=if(diffCents>0)"SOBRAN "+Store.moneyCents(diffCents) else "FALTAN "+Store.moneyCents(-diffCents)
      AlertDialog.Builder(this).setTitle("DIFERENCIA EN CAJA").setMessage("Efectivo contado: "+Store.moneyCents(countedCents)+"\nEfectivo esperado: "+Store.moneyCents(expectedCents)+"\nDiferencia: "+diffText+"\n\n¿Cerrar el turno con esta diferencia?").setPositiveButton("SÍ, CERRAR ASÍ"){_,_->pendingCountedCash=amount;markCloseTime();dialog.dismiss();sendReport(true)}.setNegativeButton("REVISAR",null).show()
      return@setOnClickListener
     }
     pendingCountedCash=amount;markCloseTime();dialog.dismiss();sendReport(true)
    }}
    dialog.show()
    return
   }
   // M17: la hora de cierre solo se marca cuando el efectivo ya está confirmado.
   markCloseTime()
  }
  if(Store.shift(this)==null)return
  val saved=getSharedPreferences("sene_ventas_local",0).getString("report_tree_uri",null)
  if(saved.isNullOrBlank()){
   pendingFinalReport=final
   AlertDialog.Builder(this).setTitle("Elegir carpeta para reportes")
    .setMessage("La primera vez, elige dónde guardar los reportes. Recomendamos crear una carpeta llamada “Inventario SENE” y seleccionarla. SENE-VENTAS organizará automáticamente los documentos en carpetas por fecha.")
    .setPositiveButton("ELEGIR CARPETA"){_,_->val pick=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply{addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)};startActivityForResult(pick,TREE_REPORT_REQUEST)}
    .setNegativeButton("Cancelar"){_,_->clearPendingClose()}.create().also{it.setOnCancelListener{clearPendingClose()};it.show()}
   return
  }
  completeReport(final,Uri.parse(saved))
 }
 // M17: la hora de cierre se marca solo después de confirmar el efectivo contado.
 private fun markCloseTime(){val s=Store.shift(this)?:return;if(s.optLong("closingTs",0L)==0L){s.put("closingTs",System.currentTimeMillis()).put("closed",stamp());Store.saveShift(this,s)}}
 // M17/B9: si el cierre se cancela o falla, no queda ni contado ni hora de cierre guardados.
 private fun clearPendingClose(){pendingCountedCash=null;closingInProgress=false;pendingFinalReport=false;val s=Store.shift(this);if(s!=null){var changed=false;for(key in listOf("closingTs","closed","finishPending","closingType","closingReason","closingBy","earlyExit","completedWorkday")){if(s.has(key)){s.remove(key);changed=true}};if(changed)Store.saveShift(this,s)}}
 private fun saveReportToPhone(){
  val intent=Intent(Intent.ACTION_CREATE_DOCUMENT).apply{
   addCategory(Intent.CATEGORY_OPENABLE)
   type="text/plain"
   putExtra(Intent.EXTRA_TITLE,"SENE-VENTAS-REPORTE.txt")
  }
  try{startActivityForResult(intent,SAVE_REPORT_REQUEST)}catch(e:Exception){msg("No se pudo abrir el selector para guardar el reporte TXT")}
 }
 private fun completeReport(final:Boolean,tree:Uri){
  val s=Store.shift(this)?:return
  try{
   if(final && s.optLong("closingTs",0L)==0L){s.put("closingTs",System.currentTimeMillis()).put("closed",stamp());Store.saveShift(this,s)}
   if(final&&pendingCountedCash!=null){s.put("countedCash",pendingCountedCash);Store.saveShift(this,s)}
   // Publicar el stock compartido como nuevo inventario maestro y conservar la copia individual.
   val currentProducts=Store.products(this)
   Store.publishMasterProducts(this,currentProducts)
   InventoryArchive.save(this,currentProducts)
   InventoryArchive.save(this,currentProducts,s.optString("employeeId").takeIf{it.isNotBlank()},s.optString("worker"))
   val file=ReportFile.update(this)
   val closureNote=when(s.optString("closingType")){
    "EARLY_EXIT"->"🗣 CIERRE ANTISIPADO 💢\nTRABAJADOR: "+s.optString("worker")+"\nMOTIVO: "+s.optString("closingReason")+"\nHORA DE CIERRE: "+s.optString("closed")+"\n"
    "ADMIN_FORCED"->"CIERRE ADMINISTRATIVO FORZADO\nTRABAJADOR: "+s.optString("worker")+"\nMOTIVO: "+s.optString("closingReason")+"\nHORA DE CIERRE: "+s.optString("closed")+"\nREALIZADO POR: PATRÓN\n"
    else->""
   }
   val body=(if(closureNote.isNotBlank())closureNote+"\n" else "")+file.readText(Charsets.UTF_8)+REPORT_BACKUP_NOTE
   file.writeText(body,Charsets.UTF_8)
   saveDailyReport(tree,file,s.optString("employeeId"),s.optString("worker"))
   // Paquete [SYNC] con los eventos pendientes (protocolo v1, diccionario
   // docs/DICCIONARIO-SYNC-v1.md). Sin WhatsApp. El paquete queda guardado
   // en SYNC-PENDIENTES/ y SyncTransport lo envía al servidor en segundo
   // plano (best-effort: nunca bloquea ni rompe nada); los eventos siguen
   // pendientes hasta el ACK.
   // Cierre de caja [EC] CC: se emite ANTES de construir el paquete para que
   // viaje en el paquete que se manda al cerrar el turno (antes se emitía
   // después, en finishReportLocally, y quedaba esperando hasta 3 horas).
   // Solo al cerrar (final); los reportes intermedios no cierran la caja.
   val counted=pendingCountedCash
   if(final)SeneSync.emitCashClose(this,s.optString("shiftId"),Store.cashBalance(this),s.optLong("closingTs",System.currentTimeMillis()),counted)
   // Salida de asistencia [EC] AS: se registra ANTES de construir el paquete
   // para que viaje en el paquete que se manda al cerrar el turno (antes se
   // registraba después, en finishReportLocally, y quedaba esperando hasta
   // el turno siguiente). Solo al cerrar (final).
   if(final)s.optString("employeeId").takeIf{it.isNotBlank()}?.let{id->EmployeePayroll.recordShiftEnd(this,id,s.optLong("closingTs",System.currentTimeMillis()),s.optString("closingReason"),s.optString("closingBy"),s.optBoolean("completedWorkday",false))}
   val syncInstallationId=ActivationApi.installationId(this)
   val syncPackage=SeneSync.buildAndSavePackage(this,syncInstallationId)
   if(syncPackage!=null)SyncTransport.sendPackageBestEffort(this,syncPackage,syncInstallationId)
   // F-28: el aviso dice la verdad: el paquete ya se construyó y el envío
   // ya empezó (se reintenta solo si falla, F-10); si no había nada
   // pendiente, no hay paquete que enviar.
   finishReportLocally(final,syncPackage!=null)
  }catch(e:Exception){clearPendingClose();msg("No se pudo guardar el reporte. No se cerró el turno ni se reactivaron las ventas: "+(e.message?:"error"))}
 }
 private fun finishReportLocally(final:Boolean,packageSent:Boolean){
  val shift=Store.shift(this)
  if(final){
   // La salida de asistencia (AS) ya se registró en completeReport, antes de construir el paquete.
   SeneNotifications.cancelShiftEnd(this);pendingCountedCash=null;closingInProgress=false;Store.saveShift(this,null);ticket.clear();freeSaleItems.clear();startActivity(Intent(this,InicioTurnoActivity::class.java));finish()
  } else if(shift!=null){
   shift.put("lastReport",System.currentTimeMillis()).put("reportCount",shift.optInt("reportCount",0)+1);Store.saveShift(this,shift);reportDialog?.dismiss();sell.isEnabled=true;sell.alpha=1f;updateReportCountdown();msg(if(packageSent)"Reporte guardado. Se envía solo al servidor." else "Reporte guardado en el teléfono. No había nada que enviar.")
  }
 }
 private fun saveDailyReport(tree:Uri,source:java.io.File,employeeId:String="",workerName:String=""):Uri{
  val resolver=contentResolver
  val base=if(employeeId.isNotBlank())WorkerArchive.profileSection(this,tree,employeeId,workerName,"REPORTES") else DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree))
  val date=SimpleDateFormat("yyyy-MM-dd",Locale.US).format(Date())
  fun findChild(parent:Uri,name:String):Uri?{
   val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getDocumentId(parent))
   resolver.query(children,arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME),null,null,null)?.use{cur->
    val idCol=cur.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);val nameCol=cur.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
    while(cur.moveToNext())if(nameCol>=0&&idCol>=0&&cur.getString(nameCol)==name)return DocumentsContract.buildDocumentUriUsingTree(tree,cur.getString(idCol))
   }
   return null
  }
  val folder=findChild(base,date)?:DocumentsContract.createDocument(resolver,base,DocumentsContract.Document.MIME_TYPE_DIR,date)?:throw java.io.IOException("No se pudo crear la carpeta del día")
  val time=SimpleDateFormat("HH-mm-ss",Locale.US).format(Date())
  val name="SENE-VENTAS-$date-$time.txt"
  val target=DocumentsContract.createDocument(resolver,folder,"text/plain",name)?:throw java.io.IOException("No se pudo crear el TXT")
  resolver.openOutputStream(target,"w")?.use{out->source.inputStream().use{it.copyTo(out)}}?:throw java.io.IOException("No se pudo escribir el TXT")
  return target
 }
 private fun stock(){
  val products=Store.products(this)
  val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(14),dp(8),dp(14),dp(8));setBackgroundColor(SENE_BG)}
  val scroll=ScrollView(this).apply{isFillViewport=true;addView(panel)}
  var low=0;var total=0
  for(i in 0 until products.length()){
   val item=products.optJSONObject(i)?:continue;total++
   val quantity=item.optInt("stock");if(quantity<=5)low++
   val card=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(14),dp(12),dp(14),dp(12));background=rounded(0xFFFFFFFF.toInt(),15,SENE_BORDER)}
   card.addView(TextView(this).apply{text=item.optString("name");textSize=16f;setTextColor(SENE_TEXT);typeface=Typeface.create("sans-serif",Typeface.BOLD)})
   card.addView(TextView(this).apply{text="CÓDIGO  "+item.optString("code")+"   •   PRECIO  "+Store.money(item.optDouble("price"));textSize=12f;setTextColor(SENE_MUTED);setPadding(0,dp(5),0,dp(7))})
   card.addView(TextView(this).apply{text="EXISTENCIA:  "+quantity+" "+if(quantity==1)"pieza" else "piezas";textSize=14f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(if(quantity<=5)0xFFB3261E.toInt() else 0xFF168B45.toInt());background=rounded(if(quantity<=5)0xFFFFEEEE.toInt() else 0xFFEAF6EF.toInt(),10);setPadding(dp(10),dp(8),dp(10),dp(8))})
   card.addView(TextView(this).apply{text=if(item.optString("aisle").isBlank()&&item.optString("shelf").isBlank())"Sin pasillo ni estante asignado" else "Pasillo: "+item.optString("aisle").ifBlank{"-"}+"   •   Estante: "+item.optString("shelf").ifBlank{"-"};textSize=12f;setTextColor(SENE_MUTED);setPadding(0,dp(4),0,0)})
   val lp=LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(8);panel.addView(card,lp)
  }
  panel.addView(TextView(this).apply{text="PRODUCTOS: "+total+"     •     STOCK BAJO: "+low;textSize=13f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(GREEN_DARK);setPadding(dp(5),dp(5),dp(5),dp(10))},0)
  panel.addView(TextView(this).apply{text="Última actualización de inventario: "+Store.stockUpdatedAtText(this@MainActivity);textSize=12f;setTextColor(SENE_MUTED);setPadding(dp(5),dp(2),dp(5),dp(10))})
 AlertDialog.Builder(this).setTitle("INVENTARIO · EXISTENCIAS").setView(scroll).setPositiveButton("CERRAR",null).show()
 }
 override fun onActivityResult(r:Int,c:Int,d:Intent?){super.onActivityResult(r,c,d);if(r==TREE_REPORT_REQUEST&&c!=RESULT_OK){clearPendingClose();return};if(r==TREE_REPORT_REQUEST&&c==RESULT_OK){val tree=d?.data?:return;try{contentResolver.takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION);getSharedPreferences("sene_ventas_local",0).edit().putString("report_tree_uri",tree.toString()).apply();WorkerProfiles.all(this).forEach{WorkerArchive.ensureProfileFolders(this,it.id,it.name)};if(pendingFinalReport)sendReport(true) else completeReport(false,tree)}catch(e:Exception){msg("No se pudo guardar el acceso a la carpeta: "+(e.message?:"error"))};return};if(r==SAVE_REPORT_REQUEST&&c==RESULT_OK){val uri=d?.data?:return;try{val file=ReportFile.update(this);contentResolver.openOutputStream(uri)?.use{out->file.inputStream().use{it.copyTo(out)}};msg("Reporte TXT guardado en la ubicación que elegiste")}catch(e:Exception){msg("No se pudo guardar el TXT: "+(e.message?:"error"))};return};if(r==SCAN_REQUEST){if(c!=RESULT_OK){clearScanState();return};val codes=d?.getStringArrayListExtra(SCAN_CODES);if(codes.isNullOrEmpty()){clearScanState();return};val scanned=codes.last();when{scanningLocateProduct->{scanningLocateProduct=false;handleLocateProductScan(scanned)};scanningTicketCorrection->{scanningTicketCorrection=false;handleTicketCorrectionScan(scanned)};correctionStage>0->handleCorrectionProductScan(scanned);else->reviewScannedCodes(codes)};return};val x=IntentIntegrator.parseActivityResult(r,c,d);if(x!=null){if(x.contents!=null){if(mesaAbierta!=0)addCodeMesa(x.contents) else addCode(x.contents)} else clearScanState()}}
}

class AgregarInventarioActivity:Activity(){
 private lateinit var code:EditText;private lateinit var name:EditText;private lateinit var price:EditText;private lateinit var qty:EditText;private lateinit var providerPayment:EditText;private lateinit var category:EditText;private lateinit var aisle:EditText;private lateinit var shelf:EditText;private var existing:JSONObject?=null
 // L54 (auditoría 2026-12-07, B26): esta actividad NO tenía puerta propia
 // de licencia: dependía de que MainActivity la hubiera filtrado, así
 // que si la licencia vencía dentro de la sesión se podía seguir
 // agregando inventario y pagando a proveedor. La puerta se revisa al
 // abrir y al volver a la actividad, igual que en MainActivity.
 override fun onCreate(b:Bundle?){super.onCreate(b);enforceLicenseGate(this){draw();intent.getStringExtra("prefill_code")?.takeIf{it.isNotBlank()}?.let{code.setText(it);find()}}}
 private lateinit var deviceClock:TextView;private lateinit var internetClock:TextView;private val clockHandler=Handler(Looper.getMainLooper());private val clockTick=object:Runnable{override fun run(){if(::deviceClock.isInitialized)deviceClock.text="Hora del celular: "+stamp();clockHandler.postDelayed(this,1000)}}
 override fun onResume(){super.onResume();enforceLicenseGate(this){};if(::deviceClock.isInitialized)clockHandler.post(clockTick)}
 override fun onPause(){clockHandler.removeCallbacks(clockTick);super.onPause()}
 private fun consultProviderInternetTime(forceRefresh:Boolean=false){internetClock.text="Hora de Internet: consultando…";Thread{val value=if(forceRefresh)InternetTimeCache.refreshNow(this){internetTimeMillis()}else InternetTimeCache.currentTimeMillis(this){internetTimeMillis()};val text=value?.let{SimpleDateFormat("dd/MM/yyyy HH:mm:ss",Locale("es","MX")).format(Date(it))}?: "No disponible";runOnUiThread{if(::internetClock.isInitialized)internetClock.text="Hora de Internet: "+text}}.start()}
 private fun draw(){val v=page("Agregar Inventario - Llegó proveedor");deviceClock=txt("Hora del celular: "+stamp(),14f);internetClock=txt("Hora de Internet: consultando…",14f);v.addView(deviceClock);v.addView(internetClock);v.addView(txt("CAJA DISPONIBLE: "+Store.money(Store.cashBalance(this)),17f));v.addView(button("ACTUALIZAR HORA DE INTERNET",false){consultProviderInternetTime(true)});code=input("Escanea o escribe código");name=input("Descripción del producto");price=input("Precio de venta $",true);qty=input("¿Cuántos llegaron del proveedor?",true);providerPayment=input("¿Cuánto pagarás al proveedor? $",true);category=input("Categoría (opcional, ej. Bebidas)");aisle=input("Pasillo (opcional)");shelf=input("Número de estante (opcional)",true);v.addView(code);v.addView(button("ESCANEAR CÓDIGO"){openScanner()});v.addView(button("Buscar producto",false){find()});v.addView(name);v.addView(price);v.addView(qty);v.addView(providerPayment);v.addView(category);v.addView(aisle);v.addView(shelf);v.addView(txt("El pago se descontará de la caja al guardar. Si no pagarás ahora, escribe 0.",13f));v.addView(button("Continuar y confirmar"){confirm()});v.addView(button("Volver",false){finish()});display(v);consultProviderInternetTime()}
 private fun find(){existing=null;val p=Store.products(this);for(i in 0 until p.length()){val x=p.optJSONObject(i)?:continue;if(x.optString("code")==code.text.toString().trim())existing=x};if(existing!=null){name.setText(existing!!.optString("name"));price.setText(existing!!.optDouble("price").toString());category.setText(existing!!.optString("category"));aisle.setText(existing!!.optString("aisle"));shelf.setText(existing!!.optString("shelf"));price.isEnabled=false;msg("Producto existente. El precio no se puede cambiar.")}else{price.isEnabled=true;name.setText("");price.setText("");category.setText("");aisle.setText("");shelf.setText("");msg("Producto nuevo. Captura descripción y precio.")}}
 private fun confirm(){val q=qty.text.toString().toIntOrNull();val payment=if(providerPayment.text.isBlank())0.0 else parseAmount(providerPayment.text.toString());val cash=Store.cashBalance(this);
   if(existing==null){val allProducts=Store.products(this);for(i in 0 until allProducts.length()){val x=allProducts.optJSONObject(i)?:continue;if(x.optString("code")==code.text.toString().trim()){existing=x;break}}}
   if(code.text.isBlank()||q==null||q<1){msg("Revisa código y cantidad");return};if(payment==null||payment<0){msg("Captura un pago válido");return};if(Store.moneyToCents(payment)>Store.moneyToCents(cash)){msg("El pago supera la caja disponible ("+Store.money(cash)+"). No se puede registrar.");return};val priceValue=if(existing==null)parseAmount(price.text.toString()) else null;if(name.text.isBlank()){msg("Captura la descripción del producto");return};if(existing==null&&priceValue==null){msg("Captura el precio");return};val old=existing?.optInt("stock")?:0;val summary="Código: "+code.text+"\nDescripción: "+name.text+"\nPrecio: "+price.text+"\nPasillo: "+aisle.text+"\nEstante: "+shelf.text+"\nStock actual: "+old+"\nCantidad que llegó: "+q+"\nStock nuevo: "+(old+q)+"\n\nPago al proveedor: "+Store.money(payment)+"\nCaja antes del pago: "+Store.money(cash)+"\nCaja después del pago: "+Store.money(cash-payment)+"\n\nASEGÚRATE DE QUE LA CANTIDAD Y EL PAGO SEAN CORRECTOS. ESTA ACCIÓN NO SE PUEDE DESHACER."
 AlertDialog.Builder(this).setTitle("Confirmación 1 de 2").setMessage(summary).setPositiveButton("Sí, la cantidad es correcta"){_,_->AlertDialog.Builder(this).setTitle("¿Estás 100% seguro?").setMessage("Última oportunidad para revisar. Si guardas, ya no se puede deshacer.").setPositiveButton("SÍ, GUARDAR - YA REVISÉ"){_,_->save(q,payment,priceValue)}.setNegativeButton("NO, ME EQUIVOQUÉ - REVISAR",null).show()}.setNegativeButton("No, revisar cantidad",null).show()}
 private fun presentCode(products:JSONArray,codeValue:String):Boolean{for(i in 0 until products.length())if(products.optJSONObject(i)?.optString("code")==codeValue)return true;return false}
 private fun save(q:Int,payment:Double,priceValue:Double?){
  val currentCash=Store.cashBalance(this)
  if(Store.moneyToCents(payment)>Store.moneyToCents(currentCash)){msg("La caja cambió y ya no alcanza para ese pago. Revisa el monto.");return}
  val p=Store.products(this)
  val label=name.text.toString().trim()
  if(existing!=null){
   val index=(0 until p.length()).firstOrNull{p.optJSONObject(it)?.optString("code")==existing!!.optString("code")}?:run{msg("El producto ya no existe. No se guardó.");return}
   val target=p.optJSONObject(index)!!
   target.put("stock",target.optInt("stock")+q)
   if(label.isNotBlank())target.put("name",label)
   val newCategory=category.text.toString().trim();if(newCategory.isNotBlank())target.put("category",newCategory)
   val newAisle=aisle.text.toString().trim();if(newAisle.isNotBlank())target.put("aisle",newAisle)
   val newShelf=shelf.text.toString().trim();if(newShelf.isNotBlank())target.put("shelf",newShelf)
  }else{
   if(presentCode(p,code.text.toString().trim())){msg("Ese código ya existe. Busca el producto antes de agregar.");return}
   // F-03: se guarda el precio ya validado por parseAmount en confirm(),
   // nunca toDouble() sobre el texto ("100,50" reventaba aquí).
   val price=priceValue?:run{msg("El precio no es válido. No se guardó.");return}
   p.put(JSONObject().put("code",code.text.toString().trim()).put("name",label).put("price",price).put("stock",q).put("aisle",aisle.text.toString().trim()).put("shelf",shelf.text.toString().trim()).put("category",category.text.toString().trim()))
  }
  // El permiso de la carpeta INVENTARIO SENE pertenece al teléfono del patrón.
  // El trabajador debe poder registrar la recepción en su propio dispositivo sin bloquearse por ese permiso.
  val backup=StringBuilder("INVENTARIO_SENE_V1\\nActualizado: ").append(stamp()).append("\\nCódigo | Producto | Precio | Existencia | Pasillo | Estante | Categoría")
  // F-33: el precio en el respaldo lleva $ y 2 decimales (Store.money), igual que el reporte de turno.
  for(i in 0 until p.length()){
   val item=p.optJSONObject(i)?:continue
   backup.append("\\n").append(item.optString("code")).append(" | ").append(item.optString("name")).append(" | ").append(Store.money(item.optDouble("price"))).append(" | ").append(item.optInt("stock")).append(" | ").append(item.optString("aisle")).append(" | ").append(item.optString("shelf")).append(" | ").append(item.optString("category"))
  }
  var savedInSharedFolder=false
  val tree=getSharedPreferences("sene_ventas_local",0).getString("report_tree_uri",null)
  if(!tree.isNullOrBlank())try{savedInSharedFolder=InventoryArchive.save(this,p)}catch(_:Exception){}
  try{
   if(!savedInSharedFolder){val active=Store.shift(this);saveTextBackupLocal(this,"SENE-INGRESO-PROVEEDOR",backup.toString(),active?.optString("employeeId").orEmpty(),active?.optString("worker").orEmpty())}
  }catch(e:Exception){msg("No se pudo crear el respaldo local: "+(e.message?:"error"));return}
  Store.saveProducts(this,p)
  // M24 (auditoria 2026-12-07): verificacion real del stock guardado antes
  // de registrar el pago al proveedor: si lo guardado no coincide con lo
  // calculado, se reintenta una vez y si sigue mal no se registra el pago.
  fun inventorySavedOk():Boolean{val reloaded=Store.products(this);if(reloaded.length()!=p.length())return false;for(i in 0 until p.length()){val expected=p.optJSONObject(i)?:return false;val got=reloaded.optJSONObject(i)?:return false;if(got.optString("code")!=expected.optString("code")||got.optInt("stock")!=expected.optInt("stock"))return false};return true}
  if(!inventorySavedOk()){Store.saveProducts(this,p);if(!inventorySavedOk()){msg("No se pudo verificar el inventario guardado. No se registró el pago al proveedor.");return}}
  SeneSync.emitInventoryIn(this,code.text.toString().trim(),q,Store.shift(this)?.optString("employeeId").orEmpty(),payment)
  val s=Store.shift(this)?:JSONObject()
  val now=System.currentTimeMillis()
  val time=stamp()
  Store.addMove(this,JSONObject().put("ts",now).put("time",time).put("text","INGRESO DE PROVEEDOR: +"+q+" "+label+" por "+s.optString("worker")))
  if(payment>0.0)Store.addMove(this,JSONObject().put("type","PROVIDER_PAYMENT").put("ts",now).put("time",time).put("amount",payment).put("supplier",label).put("text","PAGO A PROVEEDOR por ingreso de "+q+" "+label+" | "+Store.money(payment)).put("worker",s.optString("worker")))
  val where=if(savedInSharedFolder)"INVENTARIO SENE actualizado" else "respaldo guardado en este teléfono; el reporte de turno incluirá el stock actualizado"
  msg("Ingreso guardado. "+(if(payment>0.0)"Pago descontado de caja: "+Store.money(payment)+" | " else "")+"Caja actual: "+Store.money(Store.cashBalance(this))+" | "+where)
  finish()
}
 override fun onActivityResult(r:Int,c:Int,d:Intent?){super.onActivityResult(r,c,d);if(r==SCAN_REQUEST&&c==RESULT_OK){val codes=d?.getStringArrayListExtra(SCAN_CODES);if(!codes.isNullOrEmpty()){code.setText(codes.last());find()};return};val x=IntentIntegrator.parseActivityResult(r,c,d);if(x?.contents!=null){code.setText(x.contents);find()}}
}

class PatronActivity:FragmentActivity(){
 private var pendingInventorySave=false
 override fun onCreate(b:Bundle?){super.onCreate(b);enforceLicenseGate(this){if(intent.getBooleanExtra("authorized_from_home",false)){draw()}else pin{if(currentPatronPin(this)==DEFAULT_PIN)forceDefaultPinChange{draw()}else draw()}}}
 private fun adminTag(label:String,sub:String,accent:Int=GREEN_MAIN,action:()->Unit):View {
  val tag=LinearLayout(this).apply{
   orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
   setPadding(dp(15),dp(13),dp(15),dp(13))
   background=GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,intArrayOf(0xFFFFFFFF.toInt(),SENE_BG)).apply{cornerRadius=dp(16).toFloat();setStroke(dp(1),SENE_BORDER)}
   elevation=dp(2).toFloat();isClickable=true;isFocusable=true
   setOnClickListener{action()}
  }
  val marker=View(this).apply{background=GradientDrawable().apply{setColor(accent);cornerRadius=dp(4).toFloat()}}
  tag.addView(marker,LinearLayout.LayoutParams(dp(5),dp(38)))
  val texts=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(12),0,dp(8),0)}
  texts.addView(TextView(this).apply{text=label;textSize=14f;letterSpacing=.025f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(SENE_TEXT)})
  texts.addView(TextView(this).apply{text=sub;textSize=11f;setTextColor(SENE_MUTED);setPadding(0,dp(4),0,0)})
  tag.addView(texts,LinearLayout.LayoutParams(0,-2,1f))
  tag.addView(TextView(this).apply{text="›";textSize=27f;setTextColor(accent);gravity=Gravity.CENTER})
  tag.layoutParams=LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5);bottomMargin=dp(5)}
  return tag
 }
 private fun draw(){
  val v=page("Administrador - Patrón")
  v.addView(txt("ADMINISTRACIÓN DEL NEGOCIO",12f).apply{background=rounded(SENE_TINT,12);setTextColor(GREEN_MAIN)})
  v.addView(adminTag("MIS TRABAJADORES","Perfiles, jornadas y sueldos"){startActivity(Intent(this,PayrollAdminActivity::class.java).putExtra("manage_workers",true))})
  Store.shift(this)?.let{active->v.addView(adminTag("FORZAR CIERRE DE TURNO","Turno activo: "+active.optString("worker")+" · Cierre administrativo",0xFFB3261E.toInt()){
   startActivity(Intent(this,MainActivity::class.java).putExtra("admin_force_close",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
   finish()
  })}
  v.addView(adminTag(if(getSharedPreferences(PATRON_PREFS,0).getBoolean("biometric_enabled",false))"DESACTIVAR ACCESO CON HUELLA" else "ACTIVAR ACCESO CON HUELLA","Seguridad de acceso al administrador",0xFF25845A.toInt()){togglePatronBiometric()})
  v.addView(adminTag("CAMBIAR PIN DE SOY PATRÓN","Actualiza tu clave privada"){changePatronPin()})
  v.addView(adminTag("HACER PRIMER INVENTARIO","Registrar el inventario inicial",0xFF25845A.toInt()){openFirstInventory()})
  v.addView(adminTag("AGREGAR, MODIFICAR O ELIMINAR PRODUCTO","Editar productos y existencias"){product()})
  v.addView(adminTag("CAMBIAR NÚMERO DE CONTACTO","Número de contacto al que tus trabajadores podrán contactarte"){val e=input("Número con código de país");e.setText(Store.phone(this));AlertDialog.Builder(this).setTitle("Número de contacto").setView(e).setPositiveButton("Guardar"){_,_->Store.setPhone(this,e.text.toString().filter{it.isDigit()});msg("Número guardado")}.setNegativeButton("Cancelar",null).show()})
  v.addView(adminTag("CONECTAR MI MUSE","Tu asistente con tus datos"){startActivity(Intent(this,MuseConnectActivity::class.java))})
  v.addView(adminTag("VINCULAR SENEADMIN","Escanea el QR para vincular SeneAdmin"){startActivity(Intent(this,QrConnectActivity::class.java).putExtra(QrConnectActivity.EXTRA_MODE,QrConnectActivity.MODE_LINK_SENEADMIN))})
  val advisorHidden=getSharedPreferences("sene_consejero",Context.MODE_PRIVATE).getBoolean("oculto",false)
  v.addView(adminTag(if(advisorHidden)"MOSTRAR CONSEJERO SENE" else "OCULTAR CONSEJERO SENE","El robot que te aconseja sobre ventas y existencias"){val p=getSharedPreferences("sene_consejero",Context.MODE_PRIVATE);p.edit().putBoolean("oculto",!advisorHidden).apply();msg(if(advisorHidden)"Consejero activado. Aparecerá en la pantalla de ventas." else "Consejero oculto. No aparecerá hasta que lo actives aquí.");draw()})
  v.addView(adminTag("CONSULTAR NÓMINA","Revisar nóminas de los trabajadores"){startActivity(Intent(this,PayrollAdminActivity::class.java))})
  v.addView(adminTag("VER INVENTARIO ACTUAL","Consultar productos, precios y existencias"){inventory()})
  v.addView(adminTag("GUARDAR TXT DEL STOCK","Crear respaldo del inventario",0xFF25845A.toInt()){export()})
  v.addView(adminTag("CARGAR INVENTARIO DESDE TXT","Restaurar un inventario guardado"){chooseInventoryFolder()})
  v.addView(adminTag("VOLVER A VENTAS","Regresar a la pantalla principal",SENE_MUTED){finish()})
  display(v)
 }
 private fun togglePatronBiometric(){
  val prefs=getSharedPreferences(PATRON_PREFS,Context.MODE_PRIVATE)
  val enabled=prefs.getBoolean("biometric_enabled",false)
  if(enabled){prefs.edit().putBoolean("biometric_enabled",false).apply();msg("Acceso con huella desactivado");draw();return}
  val status=BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
  if(status!=BiometricManager.BIOMETRIC_SUCCESS){msg("Este dispositivo no tiene una huella configurada o no está disponible. Configúrala en Ajustes de Android e inténtalo de nuevo.");return}
  prefs.edit().putBoolean("biometric_enabled",true).apply()
  msg("Acceso con huella activado. También podrás entrar con tu PIN.")
  draw()
 }
 private fun changePatronPin(){
  val next=input("Nuevo PIN (mínimo 4 dígitos)",true).apply{inputType=android.text.InputType.TYPE_CLASS_NUMBER}
  val confirm=input("Confirma el nuevo PIN",true).apply{inputType=android.text.InputType.TYPE_CLASS_NUMBER}
  val box=LinearLayout(this).apply{orientation=1;setPadding(dp(18),dp(8),dp(18),dp(8));addView(next);addView(confirm)}
  AlertDialog.Builder(this).setTitle("Cambiar PIN de Soy Patrón").setMessage("El PIN inicial es 2910. El nuevo PIN quedará guardado solo en este dispositivo.").setView(box)
   .setPositiveButton("GUARDAR",null).setNegativeButton("Cancelar",null).create().also{dialog->
    dialog.setOnShowListener{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
     val a=next.text.toString();val b=confirm.text.toString()
     if(a.length<4||a.length>12||a.any{!it.isDigit()}){next.error="Usa de 4 a 12 dígitos";return@setOnClickListener}
     if(a!=b){confirm.error="Los PIN no coinciden";return@setOnClickListener}
     getSharedPreferences(PATRON_PREFS,Context.MODE_PRIVATE).edit().putString("pin",a).apply()
     dialog.dismiss();msg("PIN de Soy Patrón actualizado")
    }}
    dialog.show()
   }
 }
 private var pendingFirstInventory=false
 private var firstInventoryCode:EditText?=null
 private val firstInventoryItems=JSONArray()
 private fun openFirstInventory(){
  val saved=getSharedPreferences("sene_ventas_local",0).getString("report_tree_uri",null)
  if(saved.isNullOrBlank()){
   pendingFirstInventory=true
   AlertDialog.Builder(this).setTitle("Crear carpeta INVENTARIO SENE").setMessage("Primero crea una carpeta nueva llamada INVENTARIO SENE. En el selector de archivos, pulsa Nueva carpeta, escribe exactamente INVENTARIO SENE, ábrela y presiona Usar esta carpeta. Ahí se guardará tu inventario con fecha y hora.")
    .setPositiveButton("CREAR CARPETA"){_,_->val pick=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply{addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)};startActivityForResult(pick,INVENTORY_TREE_REQUEST)}.setNegativeButton("Cancelar",null).show()
  }else firstInventoryScreen()
 }
 private fun firstInventoryScreen(){
  while(firstInventoryItems.length()>0)firstInventoryItems.remove(firstInventoryItems.length()-1)
  val root=page("Primer inventario");root.addView(txt("Escanea cada producto y captura su descripción, cantidad inicial y precio. Pulsa AGREGAR PRODUCTO para incluirlo en la lista."))
  val code=input("Código de barras / código del producto");firstInventoryCode=code
  val name=input("Descripción del producto");val qty=input("Cantidad inicial",true);val price=input("Precio de venta $",true)
  val aisle=input("Pasillo (opcional)");val shelf=input("Número de estante (opcional)",true);val category=input("Categoría (opcional, ej. Bebidas)")
  root.addView(code);root.addView(button("ESCANEAR PRODUCTO"){openScanner()});root.addView(name);root.addView(qty);root.addView(price);root.addView(aisle);root.addView(shelf);root.addView(category)
  val list=LinearLayout(this).apply{orientation=1};val count=txt("Productos agregados: 0",15f);root.addView(count);root.addView(list)
  root.addView(button("AGREGAR PRODUCTO"){
   val q=qty.text.toString().toIntOrNull();val p=parseAmount(price.text.toString())
   if(code.text.isBlank()||name.text.isBlank()||q==null||q<0||p==null||p<0){msg("Captura código, descripción, cantidad y precio válidos");return@button}
   for(i in 0 until firstInventoryItems.length())if(firstInventoryItems.optJSONObject(i)?.optString("code")==code.text.toString().trim()){msg("Ese código ya está en la lista");return@button}
   firstInventoryItems.put(JSONObject().put("code",code.text.toString().trim()).put("name",name.text.toString().trim()).put("stock",q).put("price",p).put("aisle",aisle.text.toString().trim()).put("shelf",shelf.text.toString().trim()).put("category",category.text.toString().trim()))
   val location=listOf(aisle.text.toString().trim().takeIf{it.isNotBlank()}?.let{"Pasillo $it"},shelf.text.toString().trim().takeIf{it.isNotBlank()}?.let{"Estante $it"}).filterNotNull().joinToString(" · ").ifBlank{"Ubicación no indicada"}
   list.addView(txt(code.text.toString()+" | "+name.text.toString()+"\nCantidad: "+q+"   Precio: "+Store.money(p)+"\n"+location,14f));count.text="Productos agregados: "+firstInventoryItems.length()
   code.setText("");name.setText("");qty.setText("");price.setText("");aisle.setText("");shelf.setText("");category.setText("");code.requestFocus()
  })
  root.addView(button("GUARDAR INVENTARIO"){
   if(firstInventoryItems.length()==0){msg("Agrega por lo menos un producto antes de guardar");return@button}
   AlertDialog.Builder(this).setTitle("Guardar inventario").setMessage("Se guardarán "+firstInventoryItems.length()+" productos en INVENTARIO SENE con la fecha y hora actuales. ¿Continuar?")
    .setPositiveButton("GUARDAR"){_,_->try{if(InventoryArchive.save(this,firstInventoryItems)){Store.saveProducts(this,firstInventoryItems);emitFirstInventoryEvents();getSharedPreferences("sene_ventas_local",0).edit().putBoolean("first_inventory_created",true).apply();msg("Inventario guardado correctamente en INVENTARIO SENE");draw()}else msg("No se pudo guardar. Verifica el acceso a INVENTARIO SENE.")}catch(e:Exception){msg("Error al guardar: "+(e.message?:"desconocido"))}}
    .setNegativeButton("Revisar",null).show()
  })
  root.addView(button("VOLVER",false){draw()});display(root)
 }
 private fun saveInventorySnapshot(){try{if(InventoryArchive.save(this,Store.products(this))){msg("Inventario guardado en INVENTARIO SENE");}else{pendingInventorySave=true;AlertDialog.Builder(this).setTitle("Crear carpeta INVENTARIO SENE").setMessage("En el selector, crea una carpeta nueva llamada INVENTARIO SENE, ábrela y selecciónala. Ahí se guardará tu primer inventario y los siguientes TXT.") .setPositiveButton("CREAR / SELECCIONAR CARPETA"){_,_->val pick=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply{addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)};startActivityForResult(pick,INVENTORY_TREE_REQUEST)}.setNegativeButton("Después",null).show()}}catch(e:Exception){msg("No se pudo guardar el inventario en INVENTARIO SENE: "+(e.message?:"error"))}}
 private var waitingProductScan=false
 private fun product(){
  waitingProductScan=true
  AlertDialog.Builder(this).setTitle("Agregar o modificar producto")
   .setMessage("Enciende el escáner para localizar el producto. Después podrás agregar existencia, quitar existencia, modificar el precio o borrar el producto.")
   .setPositiveButton("ENCENDER ESCÁNER"){_,_->openScanner()}
   .setNegativeButton("Cancelar",null).show()
 }
 private fun emitFirstInventoryEvents(){
  // Stock inicial [EC] SI por producto: fija la existencia en SeneAdmin (no suma).
  for(i in 0 until firstInventoryItems.length()){
   val p=firstInventoryItems.optJSONObject(i)?:continue
   SeneSync.emitStockInitial(this,p.optString("code"),p.optString("name"),p.optDouble("price"),p.optString("category"),p.optInt("stock"))
  }
 }
 private fun showProductActions(codeValue:String){
  val products=Store.products(this)
  var found:JSONObject?=null
  for(i in 0 until products.length()){val item=products.optJSONObject(i);if(item?.optString("code")==codeValue){found=item;break}}
  if(found==null){
   val name=input("Descripción del producto");val price=input("Precio de venta $",true);val stock=input("Existencia inicial",true)
   val aisle=input("Pasillo (opcional)");val shelf=input("Número de estante (opcional)",true);val category=input("Categoría (opcional, ej. Bebidas)")
   val box=LinearLayout(this).apply{orientation=1;setPadding(dp(18),dp(8),dp(18),dp(8));addView(txt("Código escaneado: "+codeValue));addView(name);addView(price);addView(stock);addView(aisle);addView(shelf);addView(category)}
   AlertDialog.Builder(this).setTitle("Producto nuevo").setView(box).setPositiveButton("GUARDAR"){_,_->
    val p=parseAmount(price.text.toString());val q=stock.text.toString().toIntOrNull()
    if(name.text.isBlank()||p==null||p<0||q==null||q<0){msg("Completa descripción, precio y existencia válidos");return@setPositiveButton}
    products.put(JSONObject().put("code",codeValue).put("name",name.text.toString().trim()).put("price",p).put("stock",q).put("aisle",aisle.text.toString().trim()).put("shelf",shelf.text.toString().trim()).put("category",category.text.toString().trim()))
    Store.saveProducts(this,products);saveInventorySnapshot();msg("Producto nuevo agregado")
   }.setNegativeButton("Cancelar",null).show()
   return
  }
  val details=found!!
  AlertDialog.Builder(this).setTitle(details.optString("name"))
   .setMessage("Código: "+codeValue+"\nPrecio: "+Store.money(details.optDouble("price"))+"\nExistencia: "+details.optInt("stock"))
   .setItems(arrayOf("AGREGAR MÁS","QUITAR EXISTENCIA","MODIFICAR PRECIO","MODIFICAR PASILLO / ESTANTE","MODIFICAR CATEGORÍA","ELIMINAR PRODUCTO")){_,which->
    when(which){
     0->adjustStock(codeValue,details,true)
     1->adjustStock(codeValue,details,false)
     2->changeProductPrice(codeValue,details)
     3->changeProductLocation(codeValue,details)
     4->changeProductCategory(codeValue,details)
     5->deleteProduct(codeValue,details)
    }
   }.setNegativeButton("Cancelar",null).show()
 }
 private fun changeProductLocation(codeValue:String,item:JSONObject){
  val aisle=input("Pasillo (opcional)").apply{setText(item.optString("aisle"))}
  val shelf=input("Número de estante (opcional)",true).apply{setText(item.optString("shelf"))}
  val box=LinearLayout(this).apply{orientation=1;setPadding(dp(18),dp(8),dp(18),dp(8));addView(aisle);addView(shelf)}
  AlertDialog.Builder(this).setTitle("Ubicación del producto").setView(box).setPositiveButton("GUARDAR"){_,_->saveProductLocation(codeValue,aisle.text.toString(),shelf.text.toString())}.setNegativeButton("Cancelar",null).show()
 }
 private fun changeProductCategory(codeValue:String,item:JSONObject){
  val category=input("Categoría (ej. Bebidas, Snacks, Limpieza)").apply{setText(item.optString("category"))}
  AlertDialog.Builder(this).setTitle("Categoría del producto").setView(category).setPositiveButton("GUARDAR"){_,_->
   val products=Store.products(this)
   for(i in 0 until products.length()){val p=products.optJSONObject(i)?:continue;if(p.optString("code")==codeValue){p.put("category",category.text.toString().trim());break}}
   Store.saveProducts(this,products);saveInventorySnapshot();SeneSync.emitCatalog(this,codeValue,item.optDouble("price"),category.text.toString().trim());msg("Categoría actualizada")
  }.setNegativeButton("Cancelar",null).show()
 }
 private fun adjustStock(codeValue:String,item:JSONObject,add:Boolean){
  val amount=input(if(add)"Cantidad que deseas agregar" else "Cantidad que deseas quitar",true)
  AlertDialog.Builder(this).setTitle(if(add)"Agregar existencia" else "Quitar existencia").setView(amount)
   .setPositiveButton("CONTINUAR"){_,_->
    val q=amount.text.toString().toIntOrNull()
    if(q==null||q<1){msg("Escribe una cantidad válida");return@setPositiveButton}
    val current=item.optInt("stock")
    if(!add&&q>current){msg("No puedes quitar más de lo que existe");return@setPositiveButton}
    val products=Store.products(this)
    for(i in 0 until products.length()){val p=products.optJSONObject(i)?:continue;if(p.optString("code")==codeValue){p.put("stock",current+(if(add)q else -q));break}}
    Store.saveProducts(this,products);saveInventorySnapshot()
    if(add)SeneSync.emitInventoryIn(this,codeValue,q,Store.shift(this)?.optString("employeeId").orEmpty()) else SeneSync.emitInventoryOut(this,codeValue,q,Store.shift(this)?.optString("employeeId").orEmpty())
    Store.addMove(this,JSONObject().put("time",stamp()).put("text",(if(add)"AJUSTE PATRÓN: +" else "AJUSTE PATRÓN: -")+q+" "+item.optString("name")))
    msg(if(add)"Existencia agregada" else "Existencia retirada")
   }.setNegativeButton("Cancelar",null).show()
 }
 private fun changeProductPrice(codeValue:String,item:JSONObject){
  val price=input("Nuevo precio de venta $",true);price.setText(item.optDouble("price").toString())
  AlertDialog.Builder(this).setTitle("Modificar precio").setView(price).setPositiveButton("GUARDAR"){_,_->
   val value=parseAmount(price.text.toString())
   if(value==null||value<0){msg("Escribe un precio válido");return@setPositiveButton}
   val products=Store.products(this)
   for(i in 0 until products.length()){val p=products.optJSONObject(i)?:continue;if(p.optString("code")==codeValue){p.put("price",value);break}}
   Store.saveProducts(this,products);saveInventorySnapshot();SeneSync.emitCatalog(this,codeValue,value,item.optString("category"));msg("Precio actualizado")
  }.setNegativeButton("Cancelar",null).show()
 }
 private fun deleteProduct(codeValue:String,item:JSONObject){
  // Solo el patrón llega aquí: showProductActions es privado de
  // PatronActivity (entra con PIN o huella). No hay borrado de producto
  // en la pantalla de ventas ni en ningún otro lado.
  if(productHasPendingMoves(codeValue)){
   AlertDialog.Builder(this).setTitle("NO SE PUEDE BORRAR TODAVÍA").setMessage("Este producto tiene ventas o movimientos pendientes de enviar a SeneAdmin.\n\nEspera a que se envíen y vuelve a intentarlo. No se borró nada.").setPositiveButton("ENTENDIDO",null).show()
   return
  }
  AlertDialog.Builder(this).setTitle("¿BORRAR ESTE PRODUCTO?")
   .setMessage("Producto: "+item.optString("name")+"\nCódigo: "+codeValue+"\nPrecio: "+Store.money(item.optDouble("price"))+"\nExistencia: "+item.optInt("stock")+"\n\nSe borrará del inventario y ya no se podrá vender. Las ventas ya hechas no se borran.")
   .setPositiveButton("SÍ, BORRAR"){_,_->
    // Borrado de producto [EC] PE: viaja a SeneAdmin en el siguiente
    // envío para que lo quite de su inventario. El servidor ya acepta PE.
    val products=Store.products(this)
    val kept=JSONArray()
    for(i in 0 until products.length()){val p=products.optJSONObject(i)?:continue;if(p.optString("code")!=codeValue)kept.put(p)}
    Store.saveProducts(this,kept);saveInventorySnapshot()
    SeneSync.emitProductDeleted(this,codeValue)
    Store.addMove(this,JSONObject().put("time",stamp()).put("text","PRODUCTO ELIMINADO: "+item.optString("name")+" ("+codeValue+")"))
    msg("Producto borrado")
   }.setNegativeButton("CANCELAR",null).show()
 }
 private fun productHasPendingMoves(codeValue:String):Boolean{
  // Eventos en la cola de sincronización que mencionan este producto
  // (ventas V con P=código:cantidad, entradas/salidas IE/IS, consumos
  // CO, dañados PD, catálogo MC y stock inicial SI con P=código).
  for(line in SeneSync.pending(this)){
   for(part in line.split("|")){
    if(!part.startsWith("P="))continue
    val value=part.removePrefix("P=")
    if(value==codeValue)return true
    for(entry in value.split(",")){if(entry.substringBefore(":")==codeValue)return true}
   }
  }
  // Ventas del turno actual guardadas en este teléfono con este código.
  val shift=Store.shift(this)
  if(shift!=null){
   val start=shift.optLong("startTs",0L)
   val sales=Store.sales(this)
   for(i in 0 until sales.length()){val s=sales.optJSONObject(i)?:continue;if(s.optLong("ts",0L)>=start&&s.optString("code")==codeValue)return true}
  }
  return false
 }
 private fun inventory(){
  val products=Store.products(this)
  val list=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))}
  if(products.length()==0)list.addView(TextView(this).apply{text="Sin productos registrados";textSize=14f;gravity=Gravity.CENTER;setTextColor(SENE_MUTED);setPadding(0,dp(24),0,dp(24))})
  for(i in 0 until products.length()){
   val item=products.optJSONObject(i)?:continue
   val card=LinearLayout(this).apply{
    orientation=LinearLayout.VERTICAL;setPadding(dp(14),dp(12),dp(14),dp(12))
    background=GradientDrawable().apply{setColor(SENE_BG);cornerRadius=dp(14).toFloat();setStroke(dp(1),SENE_BORDER)}
   }
   card.addView(TextView(this).apply{text=item.optString("name","Producto");textSize=15f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(SENE_TEXT)})
   val code=TextView(this).apply{text="CÓDIGO  •  "+item.optString("code","—");textSize=11f;setTextColor(SENE_MUTED);setPadding(0,dp(5),0,dp(8))}
   card.addView(code)
   val location=listOf(item.optString("aisle").takeIf{it.isNotBlank()}?.let{"PASILLO  •  $it"},item.optString("shelf").takeIf{it.isNotBlank()}?.let{"ESTANTE  •  $it"}).filterNotNull().joinToString("     ").ifBlank{"UBICACIÓN  •  No indicada"}
   card.addView(TextView(this).apply{text=location;textSize=11f;typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL);setTextColor(SENE_MUTED);setPadding(0,0,0,dp(8))})
   val details=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
   fun chip(label:String,value:String,weight:Float){
    val chip=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(10),dp(8),dp(10),dp(8));background=GradientDrawable().apply{setColor(SENE_TINT);cornerRadius=dp(10).toFloat()}}
    chip.addView(TextView(this).apply{text=label;textSize=9f;letterSpacing=.04f;setTextColor(SENE_MUTED)})
    chip.addView(TextView(this).apply{text=value;textSize=13f;typeface=Typeface.create("sans-serif",Typeface.BOLD);setTextColor(GREEN_DARK);setPadding(0,dp(3),0,0)})
    details.addView(chip,LinearLayout.LayoutParams(0,-2,weight).apply{marginEnd=dp(7)})
   }
   chip("PRECIO",Store.money(item.optDouble("price")),1f)
   chip("EXISTENCIA",item.optInt("stock").toString(),1f)
   card.addView(details)
   list.addView(card,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(9)})
  }
  val scroll=ScrollView(this).apply{addView(list);isFillViewport=true}
  AlertDialog.Builder(this).setTitle("INVENTARIO ACTUAL").setView(scroll).setPositiveButton("CERRAR",null).show()
 }
 private fun chooseInventoryFolder(){
  // Abrir directamente el selector de archivos, sin opciones intermedias.
  pickInventoryTxt()
 }
 private fun pickInventoryTxt(){
  val saved=getSharedPreferences("sene_ventas_local",0).getString("report_tree_uri",null)
  val pick=Intent(Intent.ACTION_OPEN_DOCUMENT).apply{
   addCategory(Intent.CATEGORY_OPENABLE)
   type="*/*"
   putExtra(Intent.EXTRA_MIME_TYPES,arrayOf("text/plain","application/octet-stream","text/*"))
   // Abrir inicialmente en la carpeta de inventarios que ya configuró el patrón.
   if(!saved.isNullOrBlank())try{
    val tree=Uri.parse(saved)
    val initial=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree))
    putExtra(DocumentsContract.EXTRA_INITIAL_URI,initial)
   }catch(_:Exception){}
   addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
  }
  try{startActivityForResult(pick,IMPORT_FILE_REQUEST)}catch(e:Exception){msg("No se pudo abrir el selector de archivos TXT: "+(e.message?:"error"))}
 }
 private fun emitRestoredInventoryEvents(products:JSONArray){
  // Stock inicial [EC] SI por producto: fija la existencia en SeneAdmin (no suma).
  for(i in 0 until products.length()){val p=products.optJSONObject(i)?:continue;SeneSync.emitStockInitial(this,p.optString("code"),p.optString("name"),p.optDouble("price"),p.optString("category"),p.optInt("stock"))}
 }
 private fun confirmSelectedInventory(uri:Uri){
  try{
   val selected=InventoryReader.readSnapshot(this,uri)
   AlertDialog.Builder(this).setTitle("Confirmar carga de inventario")
    .setMessage("Archivo: "+selected.file+"\nFecha de actualización: "+selected.updated+"\nProductos encontrados: "+selected.products.length()+"\n\nAl cargarlo se reemplazará el inventario actual. ¿Continuar?")
    .setPositiveButton("CARGAR"){_,_->Store.saveProducts(this,selected.products);emitRestoredInventoryEvents(selected.products);getSharedPreferences("sene_ventas_local",0).edit().putBoolean("first_inventory_created",true).putString("inventory_source_file",selected.file).putString("inventory_source_updated",selected.updated).putString("inventory_source_uri",uri.toString()).apply();msg("Inventario seleccionado cargado correctamente. Ya puedes iniciar turno sin volver a elegir carpeta.");draw()}
    .setNegativeButton("Cancelar",null).show()
  }catch(e:Exception){AlertDialog.Builder(this).setTitle("No se pudo cargar el TXT").setMessage((e.message?:"El archivo no es un inventario SENE válido.")+"\n\nAbre INVENTARIO SENE y selecciona un archivo TXT de inventario con fecha.").setPositiveButton("Entendido",null).show()}
 }
 private fun browseInventoryFolder(){
  AlertDialog.Builder(this).setTitle("Abrir INVENTARIO SENE")
   .setMessage("Selecciona la carpeta INVENTARIO SENE donde están guardados los inventarios. Si no aparece o está vacía, puedes buscar otra carpeta.")
   .setPositiveButton("BUSCAR CARPETA"){_,_->val pick=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply{addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)};startActivityForResult(pick,IMPORT_TREE_REQUEST)}
   .setNeutralButton("ELEGIR ARCHIVO TXT"){_,_->pickInventoryTxt()}
   .setNegativeButton("Cancelar",null).show()
 }
 private fun loadLatestInventory(tree:Uri){
  try{
   val snapshots=InventoryReader.listSnapshots(this,tree).sortedWith(compareByDescending<InventorySnapshot>{Regex("(?i)^inventario-(\\d+)\\.txt$").matchEntire(it.file)?.groupValues?.get(1)?.toLongOrNull()?:0L}.thenByDescending{snapshot->try{SimpleDateFormat("dd/MM/yyyy HH:mm:ss",Locale("es","MX")).parse(snapshot.updated)?.time?:0L}catch(_:Exception){0L}})
   if(snapshots.isEmpty()){
    AlertDialog.Builder(this).setTitle("No hay inventarios válidos")
     .setMessage("No se encontraron archivos de inventario válidos en esta carpeta. Puedes buscar otra carpeta donde esté guardado INVENTARIO SENE.")
     .setPositiveButton("BUSCAR OTRA CARPETA"){_,_->browseInventoryFolder()}
     .setNegativeButton("Cerrar",null).show()
    return
   }
   val labels=snapshots.map{snapshot->snapshot.folder+"  •  "+snapshot.file+"\nActualizado: "+snapshot.updated+"  •  "+snapshot.products.length()+" productos"}.toTypedArray()
   AlertDialog.Builder(this).setTitle("Selecciona el inventario que deseas cargar")
    .setItems(labels){_,which->
     val selected=snapshots[which]
     AlertDialog.Builder(this).setTitle("Confirmar carga de inventario")
      .setMessage("Carpeta: "+selected.folder+"\nArchivo: "+selected.file+"\nÚltima actualización: "+selected.updated+"\nProductos encontrados: "+selected.products.length()+"\n\nAl cargarlo se reemplazará el inventario actual. ¿Continuar?")
      .setPositiveButton("CARGAR"){_,_->Store.saveProducts(this,selected.products);emitRestoredInventoryEvents(selected.products);getSharedPreferences("sene_ventas_local",0).edit().putBoolean("first_inventory_created",true).putString("inventory_source_file",selected.file).putString("inventory_source_updated",selected.updated).apply();msg("Inventario seleccionado cargado correctamente");draw()}
      .setNeutralButton("VOLVER A LA LISTA"){_,_->loadLatestInventory(tree)}
      .setNegativeButton("Cancelar",null).show()
    }.setNegativeButton("BUSCAR OTRA CARPETA"){_,_->browseInventoryFolder()}.show()
  }catch(e:Exception){
   AlertDialog.Builder(this).setTitle("No se pudo leer la carpeta")
    .setMessage("No se pudieron consultar los inventarios. Puedes seleccionar otra carpeta.\n\nDetalle: "+(e.message?:"error"))
    .setPositiveButton("BUSCAR OTRA CARPETA"){_,_->browseInventoryFolder()}
    .setNegativeButton("Cerrar",null).show()
  }
 }
 override fun onActivityResult(r:Int,c:Int,d:Intent?){super.onActivityResult(r,c,d);if(r==SCAN_REQUEST&&c==RESULT_OK){val codes=d?.getStringArrayListExtra(SCAN_CODES);if(!codes.isNullOrEmpty()){if(waitingProductScan){waitingProductScan=false;showProductActions(codes.last())}else firstInventoryCode?.setText(codes.last())};return};if(r==INVENTORY_TREE_REQUEST&&c==RESULT_OK){val tree=d?.data?:return;try{contentResolver.takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION);getSharedPreferences("sene_ventas_local",0).edit().putString("report_tree_uri",tree.toString()).apply();WorkerProfiles.all(this).forEach{WorkerArchive.ensureProfileFolders(this,it.id,it.name)};if(pendingFirstInventory){pendingFirstInventory=false;firstInventoryScreen()}else if(pendingInventorySave){pendingInventorySave=false;if(InventoryArchive.save(this,Store.products(this)))msg("Primer inventario guardado en INVENTARIO SENE")}else msg("Carpeta INVENTARIO SENE guardada")}catch(e:Exception){msg("No se pudo guardar el acceso a INVENTARIO SENE: "+(e.message?:"error"))};return};if(r==IMPORT_TREE_REQUEST&&c==RESULT_OK){val tree=d?.data?:return;try{contentResolver.takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION);getSharedPreferences("sene_ventas_local",0).edit().putString("report_tree_uri",tree.toString()).apply();WorkerProfiles.all(this).forEach{WorkerArchive.ensureProfileFolders(this,it.id,it.name)};loadLatestInventory(tree)}catch(e:Exception){msg("No se pudo abrir la carpeta: "+(e.message?:"error"))};return};if(r==IMPORT_FILE_REQUEST&&c==RESULT_OK){val uri=d?.data?:return;try{contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)}catch(_:Exception){};confirmSelectedInventory(uri)}}
 private fun export(){try{if(InventoryArchive.save(this,Store.products(this)))msg("TXT de inventario guardado en INVENTARIO SENE")else{pendingInventorySave=true;AlertDialog.Builder(this).setTitle("Crear carpeta INVENTARIO SENE").setMessage("Crea una carpeta nueva llamada INVENTARIO SENE, ábrela y selecciónala para guardar el TXT.") .setPositiveButton("CREAR / SELECCIONAR"){_,_->val pick=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply{addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)};startActivityForResult(pick,INVENTORY_TREE_REQUEST)}.setNegativeButton("Cancelar",null).show()}}catch(e:Exception){msg("No se pudo guardar el TXT: "+(e.message?:"error"))}}
}

private const val SCAN_REQUEST=7412
private const val SAVE_REPORT_REQUEST=7413
private const val TREE_REPORT_REQUEST=7414
private const val IMPORT_TREE_REQUEST=7415
private const val IMPORT_FILE_REQUEST=7418
private const val START_INVENTORY_TREE_REQUEST=7416
private const val INVENTORY_TREE_REQUEST=7417
private const val SCAN_CODES="scan_codes"
// A10 / M43: una sola puerta de licencia para toda la app. Regla: sin red se
// permite trabajar con la fecha guardada mientras la licencia no esté vencida
// según esa fecha guardada; no se bloquea solo por no tener hora verificada.
// Con internet (o con hora verificada guardada, válida 24 h) la comparación usa
// esa hora verificada, nunca el reloj del teléfono. Sin hora verificada (teléfono
// reiniciado o más de 24 h sin verificar) y sin red, la fecha guardada se compara
// con el reloj del teléfono solo para detectar si ya venció: atrasar el reloj
// puede mostrar como vigente una licencia vencida hasta que vuelva a haber
// internet. Solo se bloquea si la licencia venció según la fecha guardada.
private fun runLicenseGate(activity:Activity,onResult:(allowed:Boolean,message:String)->Unit){
 Thread{
  val status=try{ActivationApi.licenseStatus(activity)}catch(_:Exception){ActivationApi.cachedLicenseStatus(activity)}
  val internetNow=InternetTimeCache.currentTimeMillis(activity){internetTimeMillis()}
  if(internetNow!=null)ActivationApi.recordVerifiedTime(activity,internetNow)
  val trustedNow=internetNow?:ActivationApi.trustedNowMillis(activity)
  val allowed=ActivationApi.gateAllowsLicense(trustedNow,status)
  val message=status?.optString("message").orEmpty().ifBlank{"No hay una suscripción vigente."}
  activity.runOnUiThread{
   if(activity.isFinishing||activity.isDestroyed)return@runOnUiThread
   onResult(allowed,message)
  }
 }.start()
}
private fun enforceLicenseGate(activity:Activity,onAllowed:()->Unit){
 runLicenseGate(activity){allowed,_->
  if(allowed)onAllowed()
  else{
   activity.startActivity(Intent(activity,LicenseExpiredActivity::class.java)
    .putExtra("business_name",ActivationApi.savedLicenseBusiness(activity))
    .putExtra("expires_at",ActivationApi.savedLicenseExpiry(activity)))
   activity.finish()
  }
 }
}
private fun hideLinkButtonWhenActive(activity:Activity,button:Button){
 Thread{
  val active=try{ActivationApi.licenseStatus(activity).optBoolean("active",false)}catch(_:Exception){false}
  activity.runOnUiThread{if(!activity.isFinishing&&!activity.isDestroyed&&active)button.visibility=View.GONE}
 }.start()
}
private fun Activity.openScanner(){
 val host=this
 runLicenseGate(host){allowed,message->
  if(allowed){
   host.startActivityForResult(Intent(host,ScanActivity::class.java),SCAN_REQUEST)
  }else{
   AlertDialog.Builder(host).setTitle("ACCEDE A SENE VENTAS")
    .setMessage(message+"\n\nPara utilizar el escáner necesitas una suscripción vigente y este dispositivo autorizado. Elige cómo deseas continuar:")
    .setPositiveButton("YA SOY CLIENTE SENE · INICIAR SESIÓN"){_,_->host.startActivity(Intent(host,AccountLoginActivity::class.java))}
    .setNeutralButton("VINCULAR SENE VENTAS"){_,_->host.startActivity(Intent(host,ActivationActivity::class.java))}
    .setNegativeButton("CANCELAR",null).show()
  }
 }
}
class ScanActivity:Activity(){
 private lateinit var scanner:DecoratedBarcodeView
 private val scanned=ArrayList<String>()
 private val handler=Handler(Looper.getMainLooper())
 private var lastCode=""
 private var lastAt=0L
 private var tone:ToneGenerator?=null
 override fun onCreate(b:Bundle?){super.onCreate(b);requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;window.setFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);WindowCompat.setDecorFitsSystemWindows(window,false);window.statusBarColor=GREEN_DARK;window.navigationBarColor=GREEN_DARK;if(Build.VERSION.SDK_INT>=29){window.isNavigationBarContrastEnforced=false;window.isStatusBarContrastEnforced=false};window.decorView.systemUiVisibility=0;if(checkSelfPermission(android.Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){requestPermissions(arrayOf(android.Manifest.permission.CAMERA),91);return};setupScanner()}
 private fun setupScanner(){
  val root=LinearLayout(this).apply{
   orientation=1
   background=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(GREEN_DARK,GREEN_MID))
  }
  ViewCompat.setOnApplyWindowInsetsListener(root){view,insets->
   val bars=insets.getInsets(WindowInsetsCompat.Type.systemBars())
   view.setPadding(dp(18),bars.top+dp(8),dp(18),bars.bottom+dp(16))
   insets
  }
  val title=TextView(this).apply{
   text="SENE  /  ESCÁNER";textSize=20f;gravity=Gravity.CENTER
   setTextColor(-1);letterSpacing=.08f;typeface=Typeface.create("sans-serif",Typeface.BOLD)
   setPadding(dp(12),dp(13),dp(12),dp(15))
  }
  root.addView(title,LinearLayout.LayoutParams(-1,-2))
  scanner=DecoratedBarcodeView(this)
  scanner.barcodeView.decoderFactory=DefaultDecoderFactory(BarcodeFormat.values().toList())
  val cameraParams=LinearLayout.LayoutParams(-1,0,1f);cameraParams.topMargin=dp(6);cameraParams.bottomMargin=dp(12)
  root.addView(scanner,cameraParams)
  val status=TextView(this).apply{
   text="ENFOCA EL CÓDIGO  •  ESCANEO CONTINUO"
   textSize=13f;gravity=Gravity.CENTER;letterSpacing=.035f;setTextColor(SENE_TEXT)
   setPadding(dp(16),dp(14),dp(16),dp(14));background=rounded(SENE_BG,15,SENE_BORDER)
  }
  root.addView(status,LinearLayout.LayoutParams(-1,-2))
  val back=Button(this).apply{
   text="VOLVER";textSize=15f;isAllCaps=false;typeface=Typeface.create("sans-serif",Typeface.BOLD);letterSpacing=.05f
   setTextColor(-1);background=GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,intArrayOf(0xFFFFB547.toInt(),0xFFE68C36.toInt())).apply{cornerRadius=dp(15).toFloat()}
   setOnClickListener{finishWithResults()}
  }
  val backParams=LinearLayout.LayoutParams(-1,dp(54));backParams.topMargin=dp(12)
  root.addView(back,backParams)
  setContentView(root);ViewCompat.requestApplyInsets(root);tone=ToneGenerator(AudioManager.STREAM_MUSIC,100)
  scanner.decodeContinuous(object:BarcodeCallback{
   override fun barcodeResult(result:BarcodeResult?){
    val value=result?.text?.trim().orEmpty();if(value.isEmpty())return
    val now=System.currentTimeMillis();if(value==lastCode&&now-lastAt<1300)return
    lastCode=value;lastAt=now;scanned.add(value);scanner.setTorchOn()
    tone?.startTone(ToneGenerator.TONE_PROP_BEEP,700);handler.removeCallbacksAndMessages(null)
    handler.postDelayed({try{scanner.setTorchOff()}catch(_:Exception){}},450)
    status.text="Detectados: "+scanned.size+"\nÚltimo código: "+value+"\nSigue escaneando; presiona VOLVER para revisar la lista."
   }
   override fun possibleResultPoints(points:MutableList<com.google.zxing.ResultPoint>?){}
  })
 }
 override fun onResume(){super.onResume();if(::scanner.isInitialized)scanner.resume()}
 override fun onPause(){if(::scanner.isInitialized)scanner.pause();super.onPause()}
 override fun onRequestPermissionsResult(r:Int,p:Array<out String>,g:IntArray){super.onRequestPermissionsResult(r,p,g);if(r==91){if(g.isNotEmpty()&&g[0]==PackageManager.PERMISSION_GRANTED)setupScanner()else{msg("Se necesita permiso de cámara para escanear");finish()}}}
 private fun finishWithResults(){setResult(RESULT_OK,Intent().putStringArrayListExtra(SCAN_CODES,scanned));finish()}
 override fun onBackPressed(){finishWithResults()}
 override fun onDestroy(){handler.removeCallbacksAndMessages(null);if(::scanner.isInitialized)try{scanner.setTorchOff()}catch(_:Exception){};tone?.release();tone=null;super.onDestroy()}
}


private fun saveReportToDownloads(activity:Activity,file:java.io.File):Uri? {
 if(Build.VERSION.SDK_INT<Build.VERSION_CODES.Q)return null
 val resolver=activity.contentResolver
 val values=android.content.ContentValues().apply {
  put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME,"SENE-VENTAS-INICIO-TURNO.txt")
  put(android.provider.MediaStore.MediaColumns.MIME_TYPE,"text/plain")
  put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,android.os.Environment.DIRECTORY_DOWNLOADS+"/SENE-VENTAS")
  put(android.provider.MediaStore.MediaColumns.IS_PENDING,1)
 }
 val uri=resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,values)?:return null
 try {
  resolver.openOutputStream(uri,"w")?.use{out->file.inputStream().use{input->input.copyTo(out)}}?:throw java.io.IOException("No se pudo escribir el reporte")
  val done=android.content.ContentValues().apply{put(android.provider.MediaStore.MediaColumns.IS_PENDING,0)}
  resolver.update(uri,done,null,null)
  return uri
 }catch(e:Exception){resolver.delete(uri,null,null);throw e}
}

private const val REPORT_BACKUP_NOTE="\n\nGuarde este reporte en una carpeta segura. Será su respaldo de inventario hasta este momento."
private fun saveTextBackupLocal(activity:Activity,prefix:String,body:String,employeeId:String="",workerName:String=""):java.io.File {
 val folder=if(employeeId.isNotBlank())WorkerArchive.localReportsFolder(activity,employeeId,workerName) else java.io.File(activity.getExternalFilesDir(null)?:activity.filesDir,"SENE VENTAS/INVENTARIO SENE")
 if(!folder.exists()&&!folder.mkdirs())throw java.io.IOException("No se pudo crear la carpeta privada de respaldo SENE VENTAS")
 val date=SimpleDateFormat("yyyy-MM-dd-HH-mm-ss-SSS",Locale.US).format(Date())
 val target=java.io.File(folder,"$prefix-$date.txt")
 target.writeText(body,Charsets.UTF_8)
 if(!target.exists()||target.length()==0L)throw java.io.IOException("No se pudo verificar el TXT de respaldo")
 return target
}
private fun saveTextBackup(activity:Activity,tree:Uri,prefix:String,body:String,employeeId:String="",workerName:String=""):Uri {
 val resolver=activity.contentResolver
 val root=if(employeeId.isNotBlank())WorkerArchive.profileSection(activity,tree,employeeId,workerName,"REPORTES") else DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree))
 val date=SimpleDateFormat("yyyy-MM-dd",Locale.US).format(Date())
 fun child(parent:Uri,name:String):Uri? {
  val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getDocumentId(parent))
  resolver.query(children,arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME),null,null,null)?.use{cur->
   val id=cur.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);val col=cur.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
   while(cur.moveToNext())if(id>=0&&col>=0&&cur.getString(col)==name)return DocumentsContract.buildDocumentUriUsingTree(tree,cur.getString(id))
  }
  return null
 }
 val folder=child(root,date)?:DocumentsContract.createDocument(resolver,root,DocumentsContract.Document.MIME_TYPE_DIR,date)?:throw java.io.IOException("No se pudo crear la carpeta de respaldo")
 val time=SimpleDateFormat("HH-mm-ss-SSS",Locale.US).format(Date())
 val target=DocumentsContract.createDocument(resolver,folder,"text/plain","$prefix-$date-$time.txt")?:throw java.io.IOException("No se pudo crear el TXT de respaldo")
 resolver.openOutputStream(target,"w")?.use{it.write(body.toByteArray(Charsets.UTF_8))}?:throw java.io.IOException("No se pudo guardar el TXT de respaldo")
 return target
}
private fun openWhatsAppText(activity:Activity,body:String):Boolean {
 var target=Store.phone(activity).filter{it.isDigit()}
 if(target.isBlank()){activity.msg("Primero registra tu número en SOY PATRÓN");return false}
 if(target.length==10)target="52"+target
 if(target.startsWith("521")&&target.length==13)target="52"+target.substring(3)
 if(target.length<12){activity.msg("El número de WhatsApp del patrón no parece válido. Incluye lada y código de país.");return false}
 if(body.startsWith("SENE-ADMIN-REPORT|1") && body.length>55000){activity.msg("El reporte cifrado supera el límite seguro para enviarlo como texto de WhatsApp. No se enviará incompleto.");return false}
 val safeBody=if(body.length>55000)body.take(55000)+"\n\n[Reporte recortado. El respaldo TXT contiene el reporte completo.]" else body
 val encoded=URLEncoder.encode(safeBody,"UTF-8")
 val links=listOf(
  Uri.parse("https://api.whatsapp.com/send?phone="+target+"&text="+encoded),
  Uri.parse("https://wa.me/"+target+"?text="+encoded)
 )
 for(pkg in listOf("com.whatsapp","com.whatsapp.w4b")){
  for(link in links){
   try{
    val intent=Intent(Intent.ACTION_VIEW,link).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    activity.startActivity(intent);return true
   }catch(_:Exception){}
  }
 }
 // Último intento: dejar que Android resuelva el enlace al chat con WhatsApp o navegador.
 try {
  activity.startActivity(Intent(Intent.ACTION_VIEW,links.last()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
  return true
 } catch(_:Exception) {}
 activity.msg("No se pudo abrir el chat del patrón. Verifica que WhatsApp esté instalado y que el número de Soy Patrón incluya lada y código de país.")
 return false
}

private fun openWhatsAppDocument(activity:Activity,uri:Uri,subject:String){ openWhatsAppText(activity,subject+REPORT_BACKUP_NOTE) }

object ReportFile {
 @Synchronized fun update(c:android.content.Context, root:org.json.JSONObject?=null):java.io.File {
  val data=root ?: run { val pref=c.getSharedPreferences("sene_ventas_local",0).getString("datos",null); try{if(pref==null)org.json.JSONObject() else org.json.JSONObject(pref)}catch(_:Exception){org.json.JSONObject()} }
  val shift=data.optJSONObject("shift") ?: org.json.JSONObject()
  data.put("sales",Store.sales(c)).put("moves",Store.moves(c))
  val out=StringBuilder("SENE VENTAS  •  REPORTE DE MOVIMIENTOS\n")
  out.append("━━━━━━━━━━━━━━━━━━━━━━━━\nETIQUETA: DATOS DEL TURNO\n")
   .append("ACTUALIZADO: ").append(stamp()).append("\nTRABAJADOR: ").append(shift.optString("worker","-"))
   .append("\nTELÉFONO: ").append(shift.optString("phone","-"))
   .append("\nHORAS DE JORNADA: ").append(shift.optInt("workHours",0)).append(" horas")
   .append("\nHORA PROGRAMADA DE SALIDA: ").append(shift.optString("expectedEnd","-"))
   .append("\nDÍAS LABORALES: ").append(shift.optJSONArray("workDaysOfWeek")?.let{a->val names=listOf("","Domingo","Lunes","Martes","Miércoles","Jueves","Viernes","Sábado");(0 until a.length()).mapNotNull{names.getOrNull(a.optInt(it))}.joinToString(", ")}?.ifBlank{"Sin configurar"}?:"Pendiente de configurar")
   .append("\nSUELDO SEMANAL: ").append(if(shift.optLong("weeklySalaryCents",0L)>0)EmployeePayroll.money(shift.optLong("weeklySalaryCents")) else "Pendiente de configurar")
   .append("\nDÍA DE PAGO: ").append(listOf("","Domingo","Lunes","Martes","Miércoles","Jueves","Viernes","Sábado").getOrNull(shift.optInt("payDay"))?:"Pendiente de configurar")
   .append("\nINICIO: ").append(shift.optString("started","-"))
   .append("\nCIERRE: ").append(shift.optString("closed","Turno en curso"))
   .append("\nCAJA INICIAL: ").append(Store.money(shift.optDouble("cash")))
   .append("\nÚLTIMA ACTUALIZACIÓN DE STOCK: ").append(Store.stockUpdatedAtText(c))
   .append("\n\nETIQUETA: VENTAS Y CORRECCIONES\n")
  val sales=data.optJSONArray("sales") ?: org.json.JSONArray();var total=0.0
  for(i in 0 until sales.length()){
   val x=sales.optJSONObject(i)?:continue
   if(x.optLong("ts")>=shift.optLong("startTs",0) && (x.optString("employeeId")==shift.optString("employeeId") || x.optString("employeeId").isBlank())){
    total+=x.optDouble("subtotal")
    val kind=when(x.optString("type","SALE")){"SALE_DELETE"->"DEVOLUCIÓN";"SALE_REPLACE_OLD"->"PRODUCTO DEVUELTO";"SALE_REPLACE_NEW"->"PRODUCTO ENTREGADO";else->"VENTA"}
    out.append("\n[ ").append(kind).append(" ] ").append(x.optString("time"))
     .append("\nPRODUCTO: ").append(x.optString("name"))
     .append(" | CANTIDAD: ").append(x.optInt("qty",1))
     .append("\nIMPORTE: ").append(Store.money(x.optDouble("subtotal")))
    if(x.optString("reason").isNotBlank())out.append("\nMOTIVO: ").append(x.optString("reason"))
   }
  }
  val moves=data.optJSONArray("moves") ?: org.json.JSONArray()
  var providerTotal=0.0;var loanTotal=0.0
  for(i in 0 until moves.length()){val x=moves.optJSONObject(i)?:continue;if(x.optLong("ts",0L)>=shift.optLong("startTs",0L) && (x.optString("employeeId")==shift.optString("employeeId") || (x.optString("employeeId").isBlank() && shift.optString("employeeId").isBlank()))){if(x.optString("type")=="PROVIDER_PAYMENT")providerTotal+=x.optDouble("amount",0.0);if(x.optString("type")=="LOAN_DISBURSEMENT")loanTotal+=x.optDouble("amount",0.0)}}
  out.append("\n\nETIQUETA: RESUMEN DE CAJA")
   .append("\nVENTAS NETAS (INCLUYE DEVOLUCIONES): ").append(Store.money(total))
   .append("\nPAGOS A PROVEEDORES: ").append(Store.money(providerTotal))
   .append("\nPRÉSTAMOS ENTREGADOS: ").append(Store.money(loanTotal))
   .append("\nEFECTIVO ESTIMADO: ").append(Store.money(Store.cashBalance(c)))
  if(shift.has("countedCash")){
   val countedCents=Store.moneyToCents(shift.optDouble("countedCash"))
   val expectedCents=Store.moneyToCents(Store.cashBalance(c))
   out.append("\nEFECTIVO CONTADO: ").append(Store.moneyCents(countedCents))
    .append("\nEFECTIVO ESPERADO: ").append(Store.moneyCents(expectedCents))
    .append("\nDIFERENCIA (CONTADO - ESPERADO): ").append(Store.moneyCents(countedCents-expectedCents))
  }
  out.append("\n\nETIQUETA: GASTOS Y MOVIMIENTOS")
  for(i in 0 until moves.length()){val x=moves.optJSONObject(i)?:continue;if(x.optLong("ts",0L)>=shift.optLong("startTs",0L) && (x.optString("employeeId")==shift.optString("employeeId") || (x.optString("employeeId").isBlank() && shift.optString("employeeId").isBlank())))out.append("\n").append(x.optString("time")).append(" | ").append(x.optString("text"))}
  out.append("\n\nETIQUETA: EXISTENCIAS ACTUALES")
  val products=data.optJSONArray("products") ?: org.json.JSONArray()
  for(i in 0 until products.length()){val x=products.optJSONObject(i)?:continue;out.append("\nPRODUCTO: ").append(x.optString("name")).append("\nCÓDIGO: ").append(x.optString("code")).append(" | PRECIO: ").append(Store.money(x.optDouble("price"))).append(" | STOCK: ").append(x.optInt("stock")).append("\nPASILLO: ").append(x.optString("aisle").ifBlank{"No indicado"}).append(" | ESTANTE: ").append(x.optString("shelf").ifBlank{"No indicado"}).append(" | CATEGORÍA: ").append(x.optString("category").ifBlank{"No indicada"})}
  val workerId=shift.optString("employeeId")
  val dir=if(workerId.isNotBlank())WorkerArchive.localReportsFolder(c,workerId,shift.optString("worker")) else (c.getExternalFilesDir(android.os.Environment.DIRECTORY_DOCUMENTS) ?: c.filesDir)
  if(!dir.exists()&&!dir.mkdirs())throw java.io.IOException("No se pudo crear la carpeta local del reporte")
  val file=java.io.File(dir,if(workerId.isBlank())"SENE-VENTAS-REPORTE.txt" else "SENE-VENTAS-REPORTE-$workerId.txt")
  file.writeText(out.toString(),Charsets.UTF_8)
  return file
 }
}

// Pantalla inicial de instalación: solo ofrece los dos recorridos de acceso.
class WelcomeActivity:Activity(){
 private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
 private fun action(label:String,primary:Boolean,click:()->Unit)=Button(this).apply{
  text=label;isAllCaps=false;textSize=16f;typeface=Typeface.create("sans-serif",Typeface.BOLD)
  minHeight=dp(62);setPadding(dp(18),dp(14),dp(18),dp(14))
  setTextColor(if(primary)-1 else GREEN_DARK)
  background=GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
   if(primary)intArrayOf(GREEN_MAIN,GREEN_MAIN) else intArrayOf(-1,-1)
  ).apply{cornerRadius=dp(15).toFloat();if(!primary)setStroke(dp(1),SENE_BORDER)}
  layoutParams=LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(9);bottomMargin=dp(9)}
  setOnClickListener{click()}
 }
 private var checking=false
 override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState);showWelcome();SeneFcmTokenRegistrar.registerIfChanged(this)}
 override fun onResume(){super.onResume();if(!isFinishing)checkExistingSession()}
 private fun checkExistingSession(){
  if(checking)return
  checking=true
  runLicenseGate(this){allowed,_->
   checking=false
   if(allowed){
    AccountLoginActivity.ensureReportWhatsApp(this) {
     if (!isFinishing && !isDestroyed) {
      startActivity(Intent(this,InicioTurnoActivity::class.java))
      finish()
     }
    }
   }
  }
 }
 private fun showWelcome(){
  val root=LinearLayout(this).apply{
   orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER
   setPadding(dp(22),dp(28),dp(22),dp(30));setBackgroundColor(SENE_BG)
  }
  val card=LinearLayout(this).apply{
   orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_HORIZONTAL
   setPadding(dp(20),dp(26),dp(20),dp(26))
   background=GradientDrawable().apply{setColor(-1);cornerRadius=dp(22).toFloat();setStroke(dp(1),SENE_BORDER)}
   elevation=dp(3).toFloat()
  }
  val logo=ImageView(this).apply{setImageResource(R.drawable.logo_sene_pv);adjustViewBounds=true;scaleType=ImageView.ScaleType.FIT_CENTER}
  card.addView(logo,LinearLayout.LayoutParams(dp(118),dp(118)).apply{bottomMargin=dp(14)})
  card.addView(TextView(this).apply{text="SENE / VENTAS";textSize=25f;gravity=Gravity.CENTER;typeface=Typeface.create("sans-serif-black",Typeface.BOLD);setTextColor(GREEN_DARK)})
  card.addView(TextView(this).apply{text="GESTIÓN INTELIGENTE";textSize=11f;letterSpacing=.16f;gravity=Gravity.CENTER;setTextColor(SENE_MUTED);setPadding(0,dp(5),0,dp(24))})
  card.addView(action("YA SOY CLIENTE SENE · INICIAR SESIÓN",true){startActivity(Intent(this,AccountLoginActivity::class.java))})
  card.addView(action("VINCULAR SENE VENTAS",false){startActivity(Intent(this,ActivationActivity::class.java))})
  root.addView(card,LinearLayout.LayoutParams(-1,-2))
  setContentView(root)
 }
}
