package com.sene.ventas

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Conocimiento conversacional aprobado para SENE IA.
 * Se guarda en almacenamiento local; nunca incluye resultados web.
 * Las cinco respuestas se conservan por pregunta y se muestra la variante principal.
 * Cada versión de la clave vuelve a sembrar las entradas desde el código.
 */
internal object SeneApprovedKnowledge {
    private const val PREFS = "sene_ia_knowledge"
    // G4 (auditoría 2026-12-07): v2. La v1 solo agregaba IDs nuevos y nunca
    // actualizaba las entradas ya guardadas, así que las correcciones del
    // código no llegaban a los teléfonos instalados. Con otra clave, seed()
    // vuelve a sembrar todas las entradas corregidas.
    private const val KEY = "approved_knowledge_v2"

    private data class Entry(
        val id: Int,
        val question: String,
        val primary: Int,
        val aliases: List<String>,
        val answers: List<String>
    )

    private val entries = listOf(
        Entry(1, "¿Qué puedo hacer en Ventas?", 5,
            listOf("que puedo hacer en ventas", "que puedo hacer desde ventas"),
            listOf(
                "En Ventas puedes registrar las operaciones que realizas, agregar productos mediante búsqueda o escáner, consultar artículos y mantener actualizado el registro de tus movimientos.",
                "En Ventas puedes registrar ventas, escanear códigos de barras, buscar productos registrados, identificar productos no registrados y agregar productos cuando tengas autorización.",
                "Desde aquí puedes trabajar con productos, registrar ventas, escanear mercancía y consultar información relacionada con tus operaciones. Si encuentras un producto que no existe, puedes iniciar su registro en inventario cuando tengas autorización.",
                "Puedo ayudarte a entender cómo registrar una venta, localizar productos, utilizar el escáner, identificar mercancía nueva y conocer cómo se relacionan las ventas con el inventario.",
                "El módulo Ventas centraliza el trabajo de venta y el registro de operaciones. Facilita la búsqueda de productos, el uso del lector de códigos y la incorporación de mercancía que todavía no está registrada."
            )
        ),
        Entry(2, "¿Dónde corrijo si me equivoco?", 5,
            listOf("donde corrijo si me equivoco", "donde corrijo un error", "me equivoque en una venta"),
            listOf(
                "Busca el registro correspondiente y verifica si tienes una opción para editarlo o corregirlo. Si no aparece, solicita ayuda al administrador.",
                "Localiza la operación en el historial de ventas y revisa las opciones disponibles. Antes de registrar otra operación para compensarla, verifica qué necesitas corregir.",
                "Revisa el inventario y, si no tienes permisos para corregirlo, pide al administrador que revise el movimiento.",
                "Dime qué dato está mal: una venta, un producto, una cantidad o un movimiento. Así puedo orientarte sobre el módulo correcto.",
                "Para corregir una venta, en la pantalla de VENTAS abre HERRAMIENTAS SENE y toca CORREGIR VENTA. Ahí escaneas el código de barras del ticket y cambias el producto. Una venta no se elimina del historial: se corrige."
            )
        ),
        Entry(3, "¿Cuánto tenemos en caja?", 4,
            listOf("cuanto tenemos en caja", "cuanto hay en caja", "saldo de caja"),
            listOf(
                "Consulta el saldo actual de caja registrado en el turno.",
                "Puedo ayudarte a revisar cuánto dinero hay en caja según los movimientos registrados.",
                "En el módulo de caja revisa ingresos, retiros, movimientos y saldo disponible, de acuerdo con tus permisos.",
                "Solo pregunta «¿Cuánto tenemos en caja?» y SENE IA consultará los registros locales para mostrarte el saldo correspondiente.",
                "SENE VENTAS facilita el control de caja mediante el registro de operaciones y movimientos, para consultar la información financiera del turno."
            )
        ),
        Entry(4, "¿Cuánto se vendió tal día?", 4,
            listOf("cuanto se vendio tal dia", "cuanto vendimos el", "ventas del dia", "ventas del dia"),
            listOf(
                "Puedes consultar el importe de las ventas de cualquier fecha en el historial diario.",
                "Dime qué día quieres revisar y te ayudaré a conocer el total de ventas registrado.",
                "SENE VENTAS permite consultar los registros de ventas por fecha para conocer los importes acumulados de cada día.",
                "Solo pregunta, por ejemplo: «¿Cuánto vendimos el 05/11/2026?». SENE IA buscará en los registros locales y te mostrará el total vendido en esa fecha.",
                "Puedes dar seguimiento a las operaciones de venta y revisar el desempeño de cada día."
            )
        ),

        Entry(6, "¿Cómo elimino una venta?", 4,
            listOf("como elimino una venta", "quiero eliminar una venta", "borrar una venta"),
            listOf(
                "Busca la venta en el historial y revisa si tienes disponible la opción para eliminarla. Si no aparece, consulta al administrador.",
                "La eliminación o corrección de una venta depende de tus permisos y de las herramientas disponibles en SENE VENTAS.",
                "Antes de eliminar, verifica que sea la operación correcta; los cambios pueden afectar registros relacionados.",
                "Una venta no se elimina del historial. Para corregirla, en la pantalla de VENTAS abre HERRAMIENTAS SENE y toca CORREGIR VENTA, escanea el código de barras del ticket y cambia el producto.",
                "SENE VENTAS organiza las operaciones comerciales. Para corregir una venta, revisa las herramientas administrativas y los permisos correspondientes."
            )
        ),

        Entry(8, "¿Qué haces?", 5,
            listOf("que haces", "que haces tu", "quien eres"),
            listOf(
                "Soy el asistente de SENE VENTAS. Estoy aquí para ayudarte con tus dudas sobre la aplicación y sus operaciones.",
                "¡Te acompaño durante tu jornada! Puedo conversar contigo, responder preguntas y ayudarte cuando tengas alguna duda.",
                "Mi función es facilitar el uso de SENE VENTAS, proporcionando información sobre ventas, inventario, caja y movimientos registrados.",
                "Soy SENE IA, tu asistente virtual. Escucho tus preguntas, interpreto lo que necesitas y te ayudo a encontrar respuestas utilizando el conocimiento de la aplicación y sus registros locales.",
                "¡Soy SENE IA! 🤖 Estoy aquí para ayudarte, resolver tus dudas, facilitar tu trabajo y hacer que utilizar SENE VENTAS sea más sencillo y agradable."
            )
        ),
        Entry(9, "Explícame cómo vender", 3,
            listOf("explicame como vender", "como vender", "como hago una venta", "guiame para vender"),
            listOf(
                "Para vender, ingresa al módulo Ventas, busca el producto que deseas vender, agrégalo a la operación y registra la venta siguiendo las opciones disponibles en pantalla.",
                "¡Claro! Te explico: entra a Ventas, busca el producto o escanea su código, selecciona el artículo, indica la cantidad, revisa los productos agregados y confirma la operación utilizando las opciones disponibles.",
                "¡Con gusto! Te puedo acompañar durante el proceso. Primero entra a Ventas y dime qué aparece en tu pantalla. Te iré indicando qué hacer.",
                "¡Vamos a realizar tu primera venta! SENE VENTAS te permite localizar productos, agregarlos a una operación y registrar tus ventas. Si tienes alguna dificultad, dime en qué paso estás y te ayudaré.",
                "El proceso de venta consiste en seleccionar los productos solicitados, verificar cantidades e importes y registrar la operación. Es importante revisar los datos antes de confirmar."
            )
        ),
        Entry(10, "No le entiendo a la aplicación", 3,
            listOf("no le entiendo a la aplicacion", "no entiendo la aplicacion", "no entiendo como funciona la app"),
            listOf(
                "¡No te preocupes! Estoy aquí para ayudarte. Dime qué parte de la aplicación se te está dificultando y te explicaré cómo utilizarla.",
                "¡Con gusto te ayudo! Vamos poco a poco. Dime en qué módulo estás y te explicaré qué hacer, paso a paso.",
                "No te preocupes, aprenderemos juntos. Primero dime qué aparece en tu pantalla y te iré guiando hasta que puedas realizar lo que necesitas.",
                "¡Para eso estoy! 🤖 Puedo orientarte sobre las funciones de SENE VENTAS. Cuéntame qué quieres hacer o qué parte no entiendes y buscaremos la manera más sencilla.",
                "SENE VENTAS está diseñado para facilitar tus actividades. Si tienes dificultades para utilizarlo, puedo orientarte en el funcionamiento de sus módulos y operaciones."
            )
        ),
        Entry(11, "¿A qué hora salgo?", 2,
            listOf("a que hora salgo", "hora de salida", "cuando termina mi jornada"),
            listOf(
                "Puedo ayudarte a consultar tu horario de salida. Déjame verificar si tienes un horario registrado.",
                "¡Claro! 😊 Vamos a revisar tu horario para saber a qué hora termina tu jornada.",
                "Solo pregúntame «¿A qué hora salgo?» y consultaré tu horario registrado para darte la hora de salida correspondiente.",
                "Tu hora de salida depende del turno que tengas asignado. Si tu horario no aparece registrado, podemos consultar con el administrador.",
                "SENE IA puede orientarte sobre tus horarios laborales. La hora de salida deberá verificarse conforme al turno asignado y a la información disponible."
            )
        ),
        Entry(12, "¿Qué puedes mejorar?", 5,
            listOf("que puedes mejorar", "que mejorarias", "como puedes mejorar"),
            listOf(
                "Puedo mejorar aprendiendo de las preguntas y respuestas que se aprueban, para comprenderte mejor y ofrecerte respuestas cada vez más útiles.",
                "Puedo ayudarte a trabajar más fácilmente, orientarte en ventas, inventario, caja y consultas, y explicarte los procesos paso a paso.",
                "Puedo ampliar mis conocimientos sobre SENE VENTAS, aprender nuevas formas de responder y mejorar mi capacidad para entender lo que necesitas.",
                "¡Muchas cosas! 🤖 Puedo mejorar mi manera de conversar, comprender tus preguntas, ayudarte a resolver problemas y orientarte mejor durante tu jornada.",
                "Mi objetivo es evolucionar contigo: mejorar mis respuestas, aprender de las experiencias aprobadas, comprender mejor SENE VENTAS y facilitar cada vez más tus actividades."
            )
        ),
        Entry(13, "¿Cómo registro una venta?", 1,
            listOf("como registro una venta"),
            listOf(
                "Para registrar una venta, entra al módulo Ventas, busca o escanea los productos, indica las cantidades y sigue el proceso de confirmación. Verifica los artículos y el total antes de finalizar."
            )
        ),
        Entry(14, "¿Cómo puedo consultar mis ventas de hoy?", 1,
            listOf("como puedo consultar mis ventas de hoy"),
            listOf(
                "Puedo ayudarte a revisar las ventas registradas durante el día y mostrarte el importe y los movimientos disponibles en los registros locales."
            )
        ),
        Entry(15, "¿Cómo consulto las ventas de otro día?", 1,
            listOf("como consulto las ventas de otro dia"),
            listOf(
                "Indícame la fecha que deseas consultar. Buscaré las operaciones locales correspondientes a ese día, si están disponibles."
            )
        ),
        Entry(16, "¿Cómo sé cuál es mi producto más vendido?", 1,
            listOf("como se cual es mi producto mas vendido"),
            listOf(
                "Podemos revisar las cantidades vendidas por producto durante el periodo disponible para identificar cuáles tienen mayor movimiento."
            )
        ),
        Entry(17, "¿Cómo sé qué productos están por agotarse?", 1,
            listOf("como se que productos estan por agotarse"),
            listOf(
                "Revisa las existencias actuales y compáralas con el mínimo que necesitas para trabajar. Los productos con pocas unidades deben revisarse primero."
            )
        ),
        Entry(18, "¿Cómo sé qué productos necesito comprar?", 1,
            listOf("como se que productos necesito comprar"),
            listOf(
                "Compara las existencias con el movimiento de ventas. Prioriza los productos de alta demanda y pocas unidades disponibles."
            )
        ),
        Entry(19, "¿Cómo identifico productos que no se venden?", 1,
            listOf("como identifico productos que no se venden"),
            listOf(
                "Revisa los productos que llevan tiempo sin registrar movimientos. Puedes considerar promociones o ajustar futuras compras."
            )
        ),
        Entry(20, "¿Cómo calculo el valor de mi inventario?", 1,
            listOf("como calculo el valor de mi inventario"),
            listOf(
                "Multiplica la cantidad existente de cada producto por su costo unitario y suma los resultados. El cálculo depende de que los costos estén correctamente registrados."
            )
        ),
        Entry(21, "¿Cómo evito quedarme sin mercancía?", 1,
            listOf("como evito quedarme sin mercancia"),
            listOf(
                "Establece existencias mínimas, revisa los productos de mayor movimiento y programa las compras antes de llegar al nivel crítico."
            )
        ),
        Entry(22, "¿Qué hago si el inventario físico no coincide?", 1,
            listOf("que hago si el inventario fisico no coincide"),
            listOf(
                "Cuenta nuevamente el producto, revisa las entradas, ventas y ajustes registrados. Identifica la diferencia antes de corregir cualquier cantidad."
            )
        ),
        Entry(23, "¿Cuál es la diferencia entre ventas y ganancias?", 1,
            listOf("cual es la diferencia entre ventas y ganancias"),
            listOf(
                "Las ventas son el dinero generado por las operaciones. La ganancia se obtiene después de restar los costos y gastos correspondientes."
            )
        ),
        Entry(24, "¿Cómo calculo mi ganancia por producto?", 1,
            listOf("como calculo mi ganancia por producto"),
            listOf(
                "Resta el costo de compra al precio de venta. Para conocer la ganancia real también debes considerar los gastos asociados."
            )
        ),
        Entry(25, "¿Cómo sé cuánto dinero debería haber en caja?", 1,
            listOf("como se cuanto dinero deberia haber en caja"),
            listOf(
                "Compara el saldo inicial con los ingresos y retiros registrados. El resultado debe coincidir con el efectivo contado, considerando otros medios de pago por separado."
            )
        ),
        Entry(26, "¿Cómo puedo controlar mejor mis gastos?", 1,
            listOf("como puedo controlar mejor mis gastos"),
            listOf(
                "Registra cada gasto con fecha, concepto e importe. Después clasifícalos y compara cuánto representan respecto a tus ventas."
            )
        ),
        Entry(27, "¿Cómo puedo atender mejor a mis clientes?", 1,
            listOf("como puedo atender mejor a mis clientes"),
            listOf(
                "Escucha lo que necesitan, ofrece opciones adecuadas, explica claramente los precios y trata cada consulta con respeto."
            )
        ),
        Entry(28, "¿Cómo puedo conseguir clientes nuevos?", 1,
            listOf("como puedo conseguir clientes nuevos"),
            listOf(
                "Aprovecha las recomendaciones, publica tus productos, mantén visible tu negocio y ofrece promociones que realmente aporten valor."
            )
        ),
        Entry(29, "¿Cómo puedo lograr que mis clientes regresen?", 1,
            listOf("como puedo lograr que mis clientes regresen"),
            listOf(
                "Ofrece buena atención, productos de calidad, precios claros y seguimiento respetuoso. La confianza ayuda a construir clientes frecuentes."
            )
        ),
        Entry(30, "¿Qué hago si un cliente se queja?", 1,
            listOf("que hago si un cliente se queja"),
            listOf(
                "Escucha sin interrumpir, identifica el problema, verifica la operación y ofrece una solución justa conforme a las políticas de tu negocio."
            )
        ),
        Entry(31, "¿Cómo puedo vender más a un mismo cliente?", 1,
            listOf("como puedo vender mas a un mismo cliente"),
            listOf(
                "Recomienda productos complementarios que realmente le sirvan. Evita presionar y explica los beneficios de cada opción."
            )
        ),
        Entry(32, "¿Cómo debo poner precio a mis productos?", 1,
            listOf("como debo poner precio a mis productos"),
            listOf(
                "Considera el costo de compra, gastos, margen deseado y precios del mercado. Comprueba que el precio permita cubrir tus costos."
            )
        ),
        Entry(33, "¿Cómo calculo un descuento?", 1,
            listOf("como calculo un descuento"),
            listOf(
                "Multiplica el precio original por el porcentaje de descuento y réstalo al precio original. Comprueba que el precio final siga siendo rentable."
            )
        ),
        Entry(34, "¿Qué promociones puedo ofrecer?", 1,
            listOf("que promociones puedo ofrecer"),
            listOf(
                "Puedes probar paquetes, descuentos por cantidad, productos complementarios o promociones temporales. Mide cuáles generan mejores resultados."
            )
        ),
        Entry(35, "¿Cómo puedo aumentar mis ventas?", 1,
            listOf("como puedo aumentar mis ventas"),
            listOf(
                "Identifica los productos más solicitados, mejora su disponibilidad, comunica sus beneficios y ofrece atención rápida. Revisa los resultados para ajustar tu estrategia."
            )
        ),
        Entry(36, "¿Cómo sé si mi negocio está creciendo?", 1,
            listOf("como se si mi negocio esta creciendo"),
            listOf(
                "Compara ventas, ganancias, clientes, gastos y movimiento de inventario entre periodos equivalentes. No te bases únicamente en el importe vendido."
            )
        ),
        Entry(37, "¿Cómo organizo mejor mi negocio?", 1,
            listOf("como organizo mejor mi negocio"),
            listOf(
                "Define tareas, horarios, responsables y procedimientos. Mantén ordenados los registros de ventas, caja, inventario y gastos."
            )
        ),
        Entry(38, "¿Qué debo revisar al abrir mi negocio?", 1,
            listOf("que debo revisar al abrir mi negocio"),
            listOf(
                "Comprueba el efectivo inicial, el estado del inventario, los productos prioritarios y que los equipos necesarios estén funcionando."
            )
        ),
        Entry(39, "¿Qué debo revisar al cerrar el día?", 1,
            listOf("que debo revisar al cerrar el dia"),
            listOf(
                "Revisa ventas, efectivo, otros medios de pago, retiros, gastos e inventario. Compara los registros con los resultados reales."
            )
        ),
        Entry(40, "¿Qué indicadores debo revisar cada semana?", 1,
            listOf("que indicadores debo revisar cada semana"),
            listOf(
                "Ventas totales, ganancia estimada, gastos, productos más vendidos, artículos agotados y diferencias de caja."
            )
        ),
        // Entrenamiento de SENE IA 2026-12-04: preguntas y respuestas reales
        // del dueño (como trabajador) y de SENE. Solo se AGREGA: las
        // entradas 1-40 quedan intactas. Las que necesitan un dato real
        // (sueldo, productos, horario, hora) NO van aquí: se resuelven con
        // datos reales en SeneChat.kt.
        Entry(41, "¿Cómo puedo corregir una venta?", 1,
            listOf("como puedo corregir una venta", "corregir una venta", "corregir venta", "como corrijo una venta", "corregir una venta cobrada"),
            listOf(
                "Para corregir una venta que ya cobraste:\n\n1. En la pantalla de VENTAS, abre HERRAMIENTAS SENE.\n2. Toca CORREGIR VENTA.\n3. Escanea el código de barras del ticket (el que dice ESCANEA PARA CORREGIR ESTA VENTA).\n4. Escribe el motivo y, si el producto está dañado, márcalo para que no regrese al inventario.\n\nNecesitas el ticket con su código de barras. Los tickets viejos que traen código QR también se pueden corregir escaneando ese QR.\n\nSi todavía no has cobrado, no la corrijas: usa Limpiar ticket y vuelve a escanear los productos."
            )
        ),
        Entry(42, "¿Cómo pedir un préstamo?", 1,
            listOf("como pedir un prestamo", "pedir un prestamo", "como solicito un prestamo", "solicitar un prestamo", "quiero un prestamo", "como pido un prestamo"),
            listOf(
                "Para pedir un préstamo:\n\n1. En la pantalla de VENTAS, toca SOLICITA.\n2. Escribe el motivo y la cantidad.\n3. Envía la solicitud.\n\nQueda en espera hasta que el patrón lo autorice. Mientras está en espera, no se descuenta de tu nómina y el dinero no se entrega.\n\nSolo puedes pedir hasta la mitad de lo que llevas ganado en la semana, y ahí mismo te dice cuánto te toca.\n\nPuedes ver cómo va en MIS SOLICITUDES."
            )
        ),
        Entry(43, "¿Qué sabes hacer?", 1,
            listOf("que sabes hacer en ventas", "en que me ayudas", "en que me puedes ayudar", "que me puedes ayudar", "que sabes hacer aqui", "en que me puedes apoyar"),
            listOf(
                "Te puedo ayudar con:\n\n- Cómo vender, escanear y cobrar.\n- Cómo corregir una venta o limpiar el ticket.\n- Cómo pedir un préstamo o un consumo, y cuánto te toca.\n- Cómo ver tu nómina y tus solicitudes.\n- Cómo iniciar y cerrar tu turno.\n- Cómo pedir vacaciones o permisos.\n- Dudas del inventario y de la caja.\n\nPregúntame lo que necesites."
            )
        ),
        Entry(44, "¿Cómo te llamas?", 1,
            listOf("como te llamas", "cual es tu nombre", "como se llama el asistente", "cual es el nombre del asistente"),
            listOf(
                "Me llamo SENE. Soy tu asistente aquí en SENE VENTAS, para ayudarte con tus dudas del trabajo."
            )
        ),
        Entry(45, "Estoy aburrido", 1,
            listOf("estoy aburrido en la tienda", "no hay clientes", "estoy aburrido que hago", "me aburro en el trabajo", "no hay nada que hacer"),
            listOf(
                "Te entiendo, hay ratos tranquilos en la tienda. Si quieres, aprovecha para revisar el inventario o ver cómo van las ventas de hoy. ¿Te ayudo con algo?"
            )
        ),
        Entry(46, "¿Cómo agrego productos al inventario?", 1,
            listOf("como agrego productos al inventario", "agregar productos al inventario", "como agrego productos", "agregar productos", "como doy de alta un producto", "agregar producto al inventario"),
            listOf(
                "Cuando llega mercancía del proveedor:\n\n1. En HERRAMIENTAS SENE, toca AGREGAR INVENTARIO.\n2. Escanea el código del producto o escríbelo.\n3. Escribe el nombre, el precio de venta y cuántos llegaron.\n4. Escribe cuánto le pagarás al proveedor (si no le pagas ahora, escribe 0).\n5. Toca Continuar y confirmar.\n\nEl pago al proveedor se descuenta de la caja al guardar."
            )
        ),
        Entry(47, "¿Cuál es el PIN de SOY PATRÓN?", 1,
            listOf("cual es el pin de soy patron", "pin de soy patron", "cual es el pin del patron", "dame el pin de soy patron", "pin soy patron", "cual es el pin de administrador"),
            listOf(
                "No te puedo dar ese PIN. Es el PIN del patrón y solo él lo sabe. Si necesitas algo de SOY PATRÓN, pídele a él que lo haga."
            )
        ),
        Entry(48, "¿Cuál es mi contraseña?", 1,
            listOf("cual es mi contrasena", "cual es mi pin", "cual es mi clave", "se me olvido mi contrasena", "olvide mi contrasena", "cual es mi contrasena de ventas", "no recuerdo mi contrasena"),
            listOf(
                "No te puedo decir tu contraseña, no la tengo guardada. Si se te olvidó, pídele al patrón que te ponga una nueva."
            )
        ),
        Entry(49, "Llegó proveedor, ¿qué hago?", 1,
            listOf("llego proveedor", "llego el proveedor", "llega proveedor", "que hago si llega el proveedor", "llego un proveedor"),
            listOf(
                "Recibe la mercancía y regístrala:\n\n1. En HERRAMIENTAS SENE, toca AGREGAR INVENTARIO.\n2. Escanea el código del producto o escríbelo.\n3. Escribe el nombre, el precio de venta y cuántos llegaron.\n4. Escribe cuánto le pagarás al proveedor (si no le pagas ahora, escribe 0).\n5. Toca Continuar y confirmar.\n\nEl pago al proveedor se descuenta de la caja al guardar."
            )
        ),
        Entry(50, "¿Cuántos años tienes?", 1,
            listOf("cuantos anos tienes", "que edad tienes", "cuantos anos tiene sene", "que edad tiene sene"),
            listOf(
                "No tengo años, soy un programa que te ayuda aquí en SENE VENTAS."
            )
        ),
        Entry(51, "¿A qué hora entré ayer?", 1,
            listOf("a que hora entre ayer", "hora de entrada de ayer", "cuando entre ayer", "a que hora llegue ayer"),
            listOf(
                "No tengo el registro de ayer aquí. El patrón lo puede ver en SeneAdmin, en el historial de turnos."
            )
        ),
        Entry(52, "Me falta dinero, ¿qué hago?", 1,
            listOf("me falta dinero", "me falta dinero en la caja", "falta dinero en la caja", "la caja no cuadra", "me sobra dinero", "me falta dinero que hago", "me falta dinero que ago"),
            listOf(
                "No te preocupes, haz esto:\n\n1. Cuenta el dinero otra vez, con calma.\n2. Revisa si diste mal un cambio o si se te pasó registrar una venta.\n3. Dile al patrón. No lo escondas: al cerrar el turno la diferencia se ve de todos modos.\n4. Al cerrar el turno, escribe la cantidad real que contaste."
            )
        ),
        Entry(53, "¿Mi patrón es enojón?", 1,
            listOf("mi patron es enojon", "el patron es enojon", "mi patron se enoja", "mi patron es malo"),
            listOf(
                "Eso no lo sé. Si necesitas hablar con él, hazlo con calma y con los datos en la mano."
            )
        ),
        Entry(54, "¿Sabes jugar?", 1,
            listOf("sabes jugar", "puedes jugar", "jugamos", "quieres jugar", "sabes jugar juegos"),
            listOf(
                "No, yo no juego. Estoy aquí para ayudarte con el trabajo. ¿Te ayudo con algo?"
            )
        ),
        Entry(55, "Un cliente quiere que le cambie un producto", 1,
            listOf("un cliente quiere que le cambie un producto", "cambiar un producto", "cambio de producto", "el cliente quiere cambiar", "devolver un producto", "cambiar producto", "un cliente quiere cambiar un producto"),
            listOf(
                "Para cambiarle un producto a un cliente:\n\n1. Pídele el ticket.\n2. En HERRAMIENTAS SENE, toca CORREGIR VENTA.\n3. Escanea el código de barras del ticket.\n4. Cambia el producto y escribe el motivo.\n5. Si el producto que devuelve está dañado, márcalo para que no regrese al inventario.\n\nNecesitas el ticket con su código de barras. Los tickets viejos que traen código QR también se pueden corregir escaneando ese QR."
            )
        ),
        Entry(56, "Pero el producto que quiere cambiar cuesta menos", 1,
            listOf("el producto cuesta menos", "el producto que quiere cuesta menos", "cuesta menos el producto", "el nuevo producto cuesta menos", "el producto que quiere cambiar cuesta menos"),
            listOf(
                "Si el producto que quiere cuesta menos, le devuelves la diferencia en efectivo. Corrige la venta con el producto nuevo, y lo que sobra se lo das al cliente."
            )
        ),
        Entry(57, "¿Eso se guarda en caja?", 1,
            listOf("eso se guarda en caja", "se guarda en caja", "la devolucion se guarda en caja", "el cambio se registra en caja", "la correccion se guarda en caja"),
            listOf(
                "Sí. Cuando corriges la venta, la caja toma en cuenta el total nuevo. El dinero que le devuelves al cliente sale de la caja. Al cerrar el turno, el efectivo que cuentes debe coincidir con las ventas ya corregidas."
            )
        ),
        Entry(58, "Me tengo que ir antes", 1,
            listOf("me tengo que ir antes", "tengo que irme antes", "me tengo que ir", "salir antes del turno", "irme antes", "me voy antes"),
            listOf(
                "Avísale al patrón primero. Para salir antes, ve a MI TURNO y toca CAMBIAR DE PERFIL, escribe el motivo y cierra tu turno ahí. Así queda registrado que saliste antes de tiempo."
            )
        ),
        Entry(59, "No me permite cerrar turno, dice que me falta tiempo", 1,
            listOf("no me permite cerrar turno", "no me deja cerrar turno", "no puedo cerrar turno", "dice que me falta tiempo", "cerrar turno me falta tiempo", "no me deja cerrar el turno"),
            listOf(
                "Sí puedes cerrarlo tú misma antes de tiempo: ve a MI TURNO y toca CAMBIAR DE PERFIL, escribe el motivo y cierra tu turno. Si prefieres, el patrón también puede hacer el cierre forzado."
            )
        ),
        Entry(60, "Mañana no podré venir", 1,
            listOf("manana no podre venir", "manana no puedo venir", "no podre venir manana", "no voy a venir manana", "manana no vengo", "no puedo venir manana"),
            listOf(
                "Avísale al patrón ahorita mismo, no esperes a mañana. Si es un permiso, pídeselo y él tiene que aprobarlo; si no lo aprueba, se te cuenta como falta."
            )
        ),
        Entry(61, "¿Qué pasa si llego tarde?", 1,
            listOf("que pasa si llego tarde", "si llego tarde que pasa", "llegue tarde", "llegar tarde", "que pasa si llego tarde al trabajo"),
            listOf(
                "Si llegas tarde, se te paga solo por el tiempo que realmente trabajes ese día. El turno se registra cuando lo inicias, así que las horas que no trabajaste no se te pagan. Avísale al patrón si vas tarde."
            )
        ),
        Entry(62, "¿Cómo conecto la impresora?", 1,
            listOf("como conecto la impresora", "conectar la impresora", "configurar la impresora", "conectar impresora bluetooth", "como se conecta la impresora"),
            listOf(
                "Para conectar la impresora:\n\n1. Enciende la impresora y el Bluetooth del teléfono.\n2. En HERRAMIENTAS SENE, toca CONECTE SU IMPRESORA.\n3. Elige la impresora de la lista y conéctala.\n4. Imprime un ticket de prueba para confirmar que quedó conectada."
            )
        ),
        Entry(63, "¿Puedo faltar mañana?", 1,
            listOf("puedo faltar manana", "puedo faltar", "puedo no venir manana", "falto manana", "puedo faltar al trabajo"),
            listOf(
                "Sí puedes, pero avísale al patrón y él tiene que aprobarlo como permiso. Si lo aprueba, no es falta. Si lo aprueba con goce de sueldo, ese día sí se te paga; si lo aprueba sin goce, ese día no se te paga. Si no lo aprueba y no vienes, se te cuenta como falta."
            )
        ),
        Entry(64, "¿Puedo agarrar una coca?", 1,
            listOf("puedo agarrar una coca", "puedo tomar una coca", "agarro una coca", "puedo agarrar un refresco", "me puedo tomar una coca"),
            listOf(
                "Sí, pero no la agarres nada más: regístrala como consumo en SOLICITA. El patrón tiene que autorizarla y se te descuenta de tu nómina."
            )
        ),
        Entry(65, "¿Puedo agarrar algo?", 1,
            listOf("puedo agarrar algo", "puedo tomar algo", "puedo agarrar un producto", "agarro algo de la tienda", "puedo agarrar algo de la tienda"),
            listOf(
                "Sí, pero no lo agarres nada más: regístralo como consumo en SOLICITA. El patrón tiene que autorizarlo y se te descuenta de tu nómina."
            )
        ),
        // G6 (auditoría 2026-12-07): la hora de entrada de mañana es un dato
        // real del horario fijo y se resuelve con ese dato en SeneChat.kt.
        // Esta respuesta solo queda como respaldo y no inventa ninguna hora.
        Entry(66, "¿A qué hora entro mañana?", 1,
            listOf("a que hora entro manana", "a que hora entro", "hora de entrada de manana", "a que hora empiezo manana", "a que hora entro al trabajo"),
            listOf(
                "Tu hora de entrada es la de tu horario fijo. Pregúntame «¿A qué hora entro mañana?» y te digo la hora exacta que tienes registrada."
            )
        ),
        Entry(67, "¿Cómo vendo un producto?", 1,
            listOf("como vendo un producto", "vender un producto", "como se vende un producto", "como hago una venta de un producto"),
            listOf(
                "Para vender:\n\n1. Escanea el código del producto o búscalo por su nombre.\n2. Se agrega al ticket.\n3. Cuando ya esté todo, toca COBRAR.\n4. Escribe con cuánto te pagan y entrega el cambio."
            )
        ),
        Entry(68, "¿Cómo inicio mi turno?", 1,
            listOf("como inicio mi turno", "iniciar mi turno", "como empiezo mi turno", "como abro mi turno"),
            listOf(
                "Para iniciar tu turno:\n\n1. Toca INICIAR TURNO.\n2. Escribe tu PIN.\n3. Cuenta el dinero de la caja y escríbelo.\n\nYa puedes vender."
            )
        ),
        Entry(69, "¿Cómo cierro mi turno?", 1,
            listOf("como cierro mi turno", "cerrar mi turno", "como termino mi turno", "como finalizo mi turno"),
            listOf(
                "Para cerrar tu turno:\n\n1. Toca CERRAR TURNO.\n2. Cuenta todo el dinero de la caja y escríbelo.\n\nSi te falta o te sobra dinero, se ve ahí mismo."
            )
        ),
        Entry(70, "¿Cómo veo cuánto vendí hoy?", 1,
            listOf("como veo cuanto vendi hoy", "como veo mis ventas de hoy", "donde veo cuanto vendi hoy", "como consulto mis ventas de hoy"),
            listOf(
                "En HERRAMIENTAS SENE, toca VENTAS DEL TURNO. Ahí ves lo que vendiste hoy, cuántas piezas y cuánto hay en caja."
            )
        ),
        Entry(71, "¿Cómo veo mi nómina?", 1,
            listOf("como veo mi nomina", "ver mi nomina", "consultar mi nomina", "donde veo mi nomina", "como reviso mi nomina"),
            listOf(
                "Toca MI NÓMINA. Ahí ves tu sueldo, tus descuentos y lo que te van a pagar."
            )
        ),
        Entry(72, "¿Cómo pido vacaciones?", 1,
            listOf("como pido vacaciones", "pedir vacaciones", "quiero vacaciones", "solicitar vacaciones", "como solicito vacaciones"),
            listOf(
                "Pídeselas al patrón. Él las aprueba en SeneAdmin. Cuando te las apruebe, esos días no puedes iniciar turno y no se te cuentan como falta. Si te las aprueba con goce de sueldo, esos días sí se te pagan; si las aprueba sin goce, no se te pagan."
            )
        ),
        Entry(73, "¿Cómo pido un permiso?", 1,
            listOf("como pido un permiso", "pedir un permiso", "quiero un permiso", "solicitar un permiso", "como solicito un permiso"),
            listOf(
                "Pídeselo al patrón. Él lo aprueba en SeneAdmin. Si lo aprueba con goce de sueldo, ese día sí se te paga; si lo aprueba sin goce, no se te paga. En cualquier caso no se te cuenta como falta. En ese día no puedes iniciar turno."
            )
        ),
        Entry(74, "¿Qué hago si el escáner no lee el código?", 1,
            listOf("que hago si el escaner no lee el codigo", "el escaner no lee el codigo", "no lee el codigo", "el escaner no funciona", "el escaner no lee"),
            listOf(
                "Escríbelo a mano. En la pantalla de ventas puedes escribir el código del producto o buscarlo por su nombre."
            )
        ),
        Entry(75, "¿Qué hago si no tengo cambio?", 1,
            listOf("que hago si no tengo cambio", "no tengo cambio", "no tengo cambio para dar", "sin cambio", "no tengo cambio suficiente"),
            listOf(
                "Dile al cliente que no tienes cambio suficiente y pídele que te pague con un billete más chico o con la cantidad exacta. No hagas la venta si no puedes dar el cambio."
            )
        ),
        Entry(76, "¿Cómo busco un producto?", 1,
            listOf("como busco un producto", "buscar un producto", "como encuentro un producto", "buscar producto por nombre"),
            listOf(
                "En la pantalla de ventas, escribe el nombre del producto o su código. Te sale en la lista y lo tocas para agregarlo al ticket."
            )
        ),
        Entry(77, "¿Cómo veo mis solicitudes?", 1,
            listOf("como veo mis solicitudes", "ver mis solicitudes", "donde veo mis solicitudes", "mis solicitudes", "revisar mis solicitudes"),
            listOf(
                "Toca MIS SOLICITUDES. Ahí ves tus préstamos y consumos, y si ya los autorizó el patrón o siguen en espera."
            )
        )
    )

    private fun normalize(value: String): String = Normalizer.normalize(value.lowercase(Locale("es", "MX")), Normalizer.Form.NFD)
        .replace(Regex("[\\u0300-\\u036f]"), "")
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("\\s+"), " ").trim()

    private fun seed(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val array = try { JSONArray(prefs.getString(KEY, "[]")) } catch (_: Exception) { JSONArray() }
        val existingIds = mutableSetOf<Int>()
        for (i in 0 until array.length()) {
            array.optJSONObject(i)?.let { existingIds.add(it.optInt("id")) }
        }
        var changed = false
        entries.forEach { entry ->
            if (entry.id in existingIds) return@forEach
            val answers = JSONArray()
            entry.answers.forEach { answers.put(it) }
            val aliases = JSONArray()
            entry.aliases.forEach { aliases.put(it) }
            array.put(JSONObject().put("id", entry.id).put("question", entry.question)
                .put("primary", entry.primary).put("aliases", aliases).put("answers", answers))
            changed = true
        }
        if (changed || !prefs.contains(KEY)) prefs.edit().putString(KEY, array.toString()).apply()
    }

    fun answer(context: Context, raw: String): String? {
        seed(context.applicationContext)
        val q = normalize(raw)
        if (q.isBlank()) return null

        // L8 (auditoria 2026-12-07): "a que hora entro hoy?" no es la
        // pregunta de manana (entrada 66): se resuelve con el startTs
        // real del turno, antes de que el alias "a que hora entro" de
        // la entrada 66 la robe y devuelva lo generico.
        if ("hoy" in q && "ayer" !in q && listOf("a que hora entro", "a que hora entre", "hora de entrada", "a que hora empiezo", "cuando entre", "cuando entro").any { q.contains(it) }) {
            return shiftEntryTodayAnswer(context)
        }

        // Las consultas que requieren datos reales siempre se resuelven con Store, no con frases genéricas.
        if (listOf("cuanto tenemos en caja", "cuanto hay en caja", "saldo de caja").any { q.contains(normalize(it)) }) return null
        if (listOf("cuanto se vendio", "cuanto vendimos", "ventas del dia", "ventas de hoy", "ventas de ayer").any { q.contains(normalize(it)) }) return null

        val match = entries
            .filter { it.id !in setOf(3, 4, 11) }
            .map { entry ->
                val score = (entry.aliases + entry.question)
                    .map(::normalize)
                    .maxOfOrNull { alias ->
                        when {
                            q == alias -> 100
                            alias.length >= 10 && q.contains(alias) -> 90
                            alias.length >= 10 && alias.contains(q) && q.length >= 10 -> 80
                            else -> 0
                        }
                    } ?: 0
                entry to score
            }
            .filter { pair -> pair.second >= 80 }
            .maxByOrNull { pair -> pair.second }?.first ?: return null

        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = try { JSONArray(prefs.getString(KEY, "[]")) } catch (_: Exception) { JSONArray() }
        for (i in 0 until stored.length()) {
            val item = stored.optJSONObject(i) ?: continue
            if (item.optInt("id") != match.id) continue
            val answers = item.optJSONArray("answers") ?: return null
            return answers.optString(item.optInt("primary", match.primary) - 1).takeIf { it.isNotBlank() }
        }
        return match.answers.getOrNull(match.primary - 1)
    }

    // L8 (auditoria 2026-12-07): hora real de entrada de hoy, del
    // startTs del turno activo (igual que "a que hora entre hoy?" en
    // SeneChat.kt, pero para la forma en presente "entro hoy").
    fun shiftEntryTodayAnswer(context: Context): String {
        val qShift = Store.shift(context) ?: return "Hoy no iniciaste turno."
        val startTs = qShift.optLong("startTs", 0L)
        if (startTs <= 0L) return "No encuentro la hora de entrada de hoy."
        val hour = SimpleDateFormat("HH:mm", Locale("es", "MX")).format(Date(startTs))
        return "Entraste hoy a las $hour."
    }

    // G5 (auditoría 2026-12-07): el turno guarda expectedEndTs y
    // expectedEnd (App.kt), no scheduledEnd/endTime/horaSalida.
    fun shiftExitAnswer(context: Context): String? {
        val qShift = Store.shift(context) ?: return null
        val endTs = qShift.optLong("expectedEndTs", 0L)
        if (endTs > 0L) {
            val hour = SimpleDateFormat("HH:mm", Locale("es", "MX")).format(Date(endTs))
            return "Tu hora de salida de este turno es a las $hour."
        }
        val expected = qShift.optString("expectedEnd").trim()
        return if (expected.isNotBlank()) {
            "Tu hora de salida registrada para este turno es: $expected."
        } else {
            "¡Claro! 😊 Vamos a revisar tu horario para saber a qué hora termina tu jornada. No encuentro una hora de salida registrada en este turno. Consulta al patrón o administrador para confirmar tu horario."
        }
    }
}
