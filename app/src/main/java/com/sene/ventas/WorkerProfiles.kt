package com.sene.ventas

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import java.util.UUID

/** Perfiles locales de trabajadores. El PIN nunca se conserva en texto claro. */
object WorkerProfiles {
    private const val PREFS = "sene_worker_profiles_v1"
    private const val KEY = "profiles"

    data class Profile(val id:String,val name:String,val phone:String,val salt:String,val pinHash:String,val role:String="",
        /** Fecha de creación del perfil (milisegundos epoch). 0 = sin fecha guardada (perfil creado antes de este cambio). */
        val createdAt:Long = 0L)

    private fun prefs(c:Context)=c.applicationContext.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
    @Synchronized fun all(c:Context):List<Profile>{
        val raw=prefs(c).getString(KEY,"[]")?: "[]"
        return try {
            val a=JSONArray(raw)
            buildList { for(i in 0 until a.length()){
                val x=a.optJSONObject(i)?:continue
                val id=x.optString("id");val name=x.optString("name")
                if(id.isNotBlank()&&name.isNotBlank())add(Profile(id,name,x.optString("phone"),x.optString("salt"),x.optString("pinHash"),x.optString("role"),x.optLong("createdAt",0L)))
            }}
        } catch(_:Exception){emptyList()}
    }
    private fun save(c:Context,items:List<Profile>):Boolean{
        val a=JSONArray()
        items.forEach{a.put(JSONObject().put("id",it.id).put("name",it.name).put("phone",it.phone).put("salt",it.salt).put("pinHash",it.pinHash).put("role",it.role).put("createdAt",it.createdAt))}
        return prefs(c).edit().putString(KEY,a.toString()).commit()
    }
    private fun digest(salt:String,pin:String):String{
        val saltBytes=ByteArray(salt.length/2){i->salt.substring(i*2,i*2+2).toInt(16).toByte()}
        val spec=PBEKeySpec(pin.toCharArray(),saltBytes,120000,256)
        return try{SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded.joinToString(""){"%02x".format(it)}}
        finally{spec.clearPassword()}
    }
    @Synchronized fun create(c:Context,name:String,phone:String,pin:String,role:String=""):Profile?{
        val clean=name.trim()
        if(clean.isBlank()||pin.length!=4||pin.any{!it.isDigit()})return null
        val existing=all(c)
        if(existing.any{it.name.equals(clean,true)})return null
        val salt=ByteArray(16).also{SecureRandom().nextBytes(it)}.joinToString(""){"%02x".format(it)}
        val profile=Profile(UUID.randomUUID().toString(),clean,phone.filter{it.isDigit()},salt,digest(salt,pin),role.trim(),
            // Fecha de creación del perfil: las faltas se cuentan solo
            // desde el día después de este día (ver EmployeePayroll).
            System.currentTimeMillis())
        return if(save(c,existing+profile)){try{WorkerArchive.ensureProfileFolders(c,profile.id,profile.name)}catch(_:Exception){};profile}else null
    }
    /** Cambia solo el puesto de un perfil (el resto queda igual). */
    @Synchronized fun updateRole(c:Context,id:String,role:String):Boolean{
        val items=all(c);val i=items.indexOfFirst{it.id==id};if(i<0)return false
        val updated=items.toMutableList();updated[i]=items[i].copy(role=role.trim())
        return save(c,updated)
    }
    fun verify(profile:Profile,pin:String):Boolean=pin.length==4&&pin.all{it.isDigit()}&&digest(profile.salt,pin)==profile.pinHash
}
