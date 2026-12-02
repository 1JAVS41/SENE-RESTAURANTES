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
        val createdAt:Long = 0L,
        /** Activo o dado de baja (ACT del TR de SeneAdmin o BT): false = no puede iniciar turno. Los perfiles viejos, sin este dato, quedan activos. */
        val active:Boolean = true)

    private fun prefs(c:Context)=c.applicationContext.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
    @Synchronized fun all(c:Context):List<Profile>{
        val raw=prefs(c).getString(KEY,"[]")?: "[]"
        return try {
            val a=JSONArray(raw)
            buildList { for(i in 0 until a.length()){
                val x=a.optJSONObject(i)?:continue
                val id=x.optString("id");val name=x.optString("name")
                if(id.isNotBlank()&&name.isNotBlank())add(Profile(id,name,x.optString("phone"),x.optString("salt"),x.optString("pinHash"),x.optString("role"),x.optLong("createdAt",0L),x.optBoolean("active",true)))
            }}
        } catch(_:Exception){emptyList()}
    }
    private fun save(c:Context,items:List<Profile>):Boolean{
        val a=JSONArray()
        items.forEach{a.put(JSONObject().put("id",it.id).put("name",it.name).put("phone",it.phone).put("salt",it.salt).put("pinHash",it.pinHash).put("role",it.role).put("createdAt",it.createdAt).put("active",it.active))}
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
        if(clean.isBlank()||pin.length !in 4..8||pin.any{!it.isDigit()})return null
        val existing=all(c)
        if(existing.any{it.name.equals(clean,true)})return null
        val salt=ByteArray(16).also{SecureRandom().nextBytes(it)}.joinToString(""){"%02x".format(it)}
        val profile=Profile(UUID.randomUUID().toString(),clean,phone.filter{it.isDigit()},salt,digest(salt,pin),role.trim(),
            // Fecha de creación del perfil: es la referencia del primer
            // inicio de turno para las faltas (ver EmployeePayroll).
            System.currentTimeMillis())
        return if(save(c,existing+profile)){try{WorkerArchive.ensureProfileFolders(c,profile.id,profile.name)}catch(_:Exception){};profile}else null
    }
    /** Activa o da de baja un perfil (ACT del TR o BT de SeneAdmin). No borra
     * nada: el perfil, sus asistencias y su nómina se conservan. */
    @Synchronized fun setActive(c:Context,id:String,active:Boolean):Boolean{
        val items=all(c);val i=items.indexOfFirst{it.id==id};if(i<0)return false
        val list=items.toMutableList();list[i]=items[i].copy(active=active)
        return save(c,list)
    }
    /** Cambia solo el puesto de un perfil (el resto queda igual). */
    @Synchronized fun updateRole(c:Context,id:String,role:String):Boolean{
        val items=all(c);val i=items.indexOfFirst{it.id==id};if(i<0)return false
        val updated=items.toMutableList();updated[i]=items[i].copy(role=role.trim())
        return save(c,updated)
    }
    /** Actualiza nombre/teléfono/fecha de creación de un perfil (el resto
     * queda igual). Null = conservar. La fecha solo se pone si el perfil
     * no tenía ninguna (createdAt<=0): nunca se reescribe la original. */
    @Synchronized fun updateDetails(c:Context,id:String,name:String?,phone:String?,createdAt:Long?):Boolean{
        val items=all(c);val i=items.indexOfFirst{it.id==id};if(i<0)return false
        val old=items[i]
        val updated=old.copy(
            name=name?.trim()?.takeIf{it.isNotBlank()} ?: old.name,
            phone=phone?.filter{it.isDigit()}?.takeIf{it.isNotBlank()} ?: old.phone,
            createdAt=if(createdAt!=null&&createdAt>0&&old.createdAt<=0)createdAt else old.createdAt)
        val list=items.toMutableList();list[i]=updated
        return save(c,list)
    }
    /** ¿Es un par sal+hash válido? Sal 32 hex, hash 64 hex. */
    fun isPinPairValid(salt:String,hash:String):Boolean{
        val hex=Regex("[0-9a-fA-F]+")
        return salt.length==32&&hash.length==64&&hex.matches(salt)&&hex.matches(hash)
    }
    /** Aplica un cambio de PIN que llegó como par sal+hash (camino inverso
     * desde SeneAdmin, campos PSL/PPH del TR). No recibe el PIN en claro:
     * guarda la sal y el hash tal como llegaron y VENTAS los verifica con
     * su propio PBKDF2. False si el par no es válido o el perfil no existe. */
    @Synchronized fun applyPinHash(c:Context,id:String,salt:String,hash:String):Boolean{
        if(!isPinPairValid(salt,hash))return false
        val items=all(c);val i=items.indexOfFirst{it.id==id};if(i<0)return false
        val list=items.toMutableList();list[i]=items[i].copy(salt=salt, pinHash=hash)
        return save(c,list)
    }
    fun verify(profile:Profile,pin:String):Boolean=pin.length in 4..8&&pin.all{it.isDigit()}&&digest(profile.salt,pin)==profile.pinHash
}
