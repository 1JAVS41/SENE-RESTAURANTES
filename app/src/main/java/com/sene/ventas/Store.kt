package com.sene.ventas
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.content.ContentValues
import org.json.JSONArray
import org.json.JSONObject
private class HistoryDb(context:Context):SQLiteOpenHelper(context,"sene_history.db",null,1){
 override fun onCreate(db:SQLiteDatabase){db.execSQL("CREATE TABLE sales (id INTEGER PRIMARY KEY AUTOINCREMENT, data TEXT NOT NULL)");db.execSQL("CREATE TABLE moves (id INTEGER PRIMARY KEY AUTOINCREMENT, data TEXT NOT NULL)")}
 override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){}
 fun migrate(context:Context){
  val prefs=context.getSharedPreferences("sene_ventas_local",0)
  if(prefs.getBoolean("history_migrated_v1",false))return
  val raw=prefs.getString("datos",null)
  val legacy=try{if(raw.isNullOrBlank())JSONObject() else JSONObject(raw)}catch(_:Exception){JSONObject()}
  val db=writableDatabase
  db.beginTransaction()
  try{
   val sales=legacy.optJSONArray("sales")?:JSONArray()
   for(i in 0 until sales.length()){val x=sales.optJSONObject(i)?:continue;db.insert("sales",null,ContentValues().apply{put("data",x.toString())})}
   val moves=legacy.optJSONArray("moves")?:JSONArray()
   for(i in 0 until moves.length()){val x=moves.optJSONObject(i)?:continue;db.insert("moves",null,ContentValues().apply{put("data",x.toString())})}
   db.setTransactionSuccessful()
  }finally{db.endTransaction()}
  legacy.remove("sales");legacy.remove("moves")
  prefs.edit().putString("datos",legacy.toString()).putBoolean("history_migrated_v1",true).apply()
 }
 fun all(table:String):JSONArray{val result=JSONArray();readableDatabase.rawQuery("SELECT data FROM $table ORDER BY id ASC",null).use{c->while(c.moveToNext())try{result.put(JSONObject(c.getString(0)))}catch(_:Exception){}};return result}
 fun replace(table:String,array:JSONArray){val db=writableDatabase;db.beginTransaction();try{db.delete(table,null,null);for(i in 0 until array.length()){val x=array.optJSONObject(i)?:continue;db.insert(table,null,ContentValues().apply{put("data",x.toString())})};db.setTransactionSuccessful()}finally{db.endTransaction()}}
 fun append(table:String,item:JSONObject){writableDatabase.insert(table,null,ContentValues().apply{put("data",item.toString())})}
 fun appendMany(table:String,items:List<JSONObject>){val db=writableDatabase;db.beginTransaction();try{for(item in items)db.insert(table,null,ContentValues().apply{put("data",item.toString())});db.setTransactionSuccessful()}finally{db.endTransaction()}}
}
object Store {
 private const val PREF="sene_ventas_local"; private const val KEY="datos"
 @Volatile private var history:HistoryDb?=null
 @Synchronized private fun db(c:Context):HistoryDb {val h=history?:HistoryDb(c.applicationContext).also{history=it};h.migrate(c.applicationContext);return h}
 private fun root(c:Context):JSONObject { val raw=c.getSharedPreferences(PREF,0).getString(KEY,null); return try { if(raw==null) JSONObject() else JSONObject(raw) } catch(e:Exception){ JSONObject() } }
 private fun put(c:Context,r:JSONObject){ c.getSharedPreferences(PREF,0).edit().putString(KEY,r.toString()).apply(); try{ReportFile.update(c,r)}catch(_:Exception){} }
 fun products(c:Context)=root(c).optJSONArray("products")?:JSONArray()
 fun masterProducts(c:Context):JSONArray{val prefs=c.getSharedPreferences(PREF,0);val saved=prefs.getString("master_products",null);if(!saved.isNullOrBlank())return try{JSONArray(saved)}catch(_:Exception){JSONArray()};val current=products(c);if(shift(c)==null)prefs.edit().putString("master_products",current.toString()).apply();return current}
 fun sales(c:Context)=db(c).all("sales")
 fun moves(c:Context)=db(c).all("moves")
 fun shift(c:Context)=root(c).optJSONObject("shift")
 fun phone(c:Context)=root(c).optString("phone","")
 fun setPhone(c:Context,p:String){ val r=root(c);r.put("phone",p);put(c,r) }
 fun saveProducts(c:Context,a:JSONArray,saveAsMaster:Boolean=true){val r=root(c);r.put("products",a).put("stockUpdatedAt",System.currentTimeMillis());if(saveAsMaster&&shift(c)==null)c.getSharedPreferences(PREF,0).edit().putString("master_products",a.toString()).apply();put(c,r)}
 fun publishMasterProducts(c:Context,a:JSONArray){c.getSharedPreferences(PREF,0).edit().putString("master_products",a.toString()).apply()}
 fun stockUpdatedAtText(c:Context):String{val ts=root(c).optLong("stockUpdatedAt",0L);return if(ts>0L)java.text.SimpleDateFormat("dd/MM/yyyy HH:mm:ss",java.util.Locale("es","MX")).format(java.util.Date(ts)) else "Sin registro previo de actualización"}
 fun saveSales(c:Context,a:JSONArray){db(c).replace("sales",a);try{ReportFile.update(c)}catch(_:Exception){}}
 fun saveShift(c:Context,s:JSONObject?){val r=root(c);if(s==null)r.remove("shift")else r.put("shift",s);put(c,r)}
// MESAS (restaurante): comandas por mesa (Mesa 1..10). Se guardan en
// "datos" como un arreglo de mesas; cada mesa tiene su id y sus
// renglones. Un renglón es igual que un renglón de venta: code, name,
// qty, price, freeSale. No se descuenta inventario hasta cobrar la mesa.
 fun mesas(c:Context):JSONArray{
  val stored=root(c).optJSONArray("mesas")
  if(stored!=null)return stored
  val fresh=JSONArray()
  for(id in 1..10)fresh.put(JSONObject().put("id",id).put("lines",JSONArray()))
  return fresh
 }
 fun saveMesas(c:Context,a:JSONArray){val r=root(c);r.put("mesas",a);put(c,r)}
 fun addSale(c:Context,x:JSONObject){addSales(c,listOf(x))}
 fun addSales(c:Context,items:List<JSONObject>){if(items.isEmpty())return;val employeeId=shift(c)?.optString("employeeId").orEmpty();items.forEach{if(it.optString("employeeId").isBlank()&&employeeId.isNotBlank())it.put("employeeId",employeeId)};db(c).appendMany("sales",items);try{ReportFile.update(c)}catch(_:Exception){}}
 fun addMove(c:Context,x:JSONObject){val employeeId=shift(c)?.optString("employeeId").orEmpty();if(x.optString("employeeId").isBlank()&&employeeId.isNotBlank())x.put("employeeId",employeeId);db(c).append("moves",x);try{ReportFile.update(c)}catch(_:Exception){}}
 // F-11: pesos a centavos REDONDEANDO, no recortando: 19.99*100 en Double
 // es 1998.9999... y recortar daría 1998 (se perdería 1 centavo).
 fun moneyToCents(value:Double):Long=kotlin.math.round(value*100.0).toLong()
 private fun providerExpensesCents(c:Context,since:Long=0L,employeeId:String?=null):Long{val all=moves(c);var total=0L;for(i in 0 until all.length()){val x=all.optJSONObject(i)?:continue;if(x.optString("type")=="PROVIDER_PAYMENT"&&x.optLong("ts",0L)>=since&&(employeeId.isNullOrBlank()||x.optString("employeeId")==employeeId||x.optString("employeeId").isBlank()))total+=moneyToCents(x.optDouble("amount",0.0))};return total}
 fun providerExpenses(c:Context,since:Long=0L,employeeId:String?=null):Double=providerExpensesCents(c,since,employeeId)/100.0
 // F-21: préstamos entregados en el turno, en centavos enteros, para que el
 // consejero pueda mostrar el renglón sin volver a calcular la caja a mano.
 // Filtra por trabajador igual que los gastos a proveedor: un movimiento
 // viejo sin trabajador cuenta para todos, como antes.
 private fun loanDisbursementsCents(c:Context,since:Long=0L,employeeId:String?=null):Long{val movements=moves(c);var total=0L;for(i in 0 until movements.length()){val x=movements.optJSONObject(i)?:continue;if(x.optString("type")=="LOAN_DISBURSEMENT"&&x.optLong("ts",0L)>=since&&(employeeId.isNullOrBlank()||x.optString("employeeId")==employeeId||x.optString("employeeId").isBlank()))total+=moneyToCents(x.optDouble("amount",0.0))};return total}
 fun loanDisbursements(c:Context,since:Long=0L,employeeId:String?=null):Double=loanDisbursementsCents(c,since,employeeId)/100.0
 // F-11: la caja se suma en centavos enteros (apertura + ventas - proveedor
 // - préstamos) para que el ESP del cierre no pierda ni un centavo.
 // F-21: esta es LA fórmula de la caja esperada; el consejero y las
 // pantallas la usan, nadie la vuelve a calcular a mano.
 fun cashBalance(c:Context):Double{val s=shift(c)?:return 0.0;val start=s.optLong("startTs",0L);val all=sales(c);var soldCents=0L;for(i in 0 until all.length()){val x=all.optJSONObject(i)?:continue;if(x.optLong("ts",0L)>=start)soldCents+=moneyToCents(x.optDouble("subtotal",0.0))};return (moneyToCents(s.optDouble("cash",0.0))+soldCents-providerExpensesCents(c,start)-loanDisbursementsCents(c,start))/100.0}
 // F-34: el texto del precio se forma desde centavos enteros (parte entera
 // y resto con / y %), sin pasar por Double: 19.99 ya no depende de que
 // 1999/100.0 sea exacto en binario. El formato visible no cambia: $ con
 // 2 decimales, SIN separador de miles ("$1000.50"), como en toda la app.
 // El negativo sale igual que antes: "$-5.00", no "-$5.00".
 fun moneyCents(cents:Long):String{val neg=cents<0;val a=if(neg)-cents else cents;return "$"+(if(neg)"-" else "")+(a/100)+"."+String.format(java.util.Locale.US,"%02d",a%100)}
 fun money(v:Double)=moneyCents(moneyToCents(v))
}