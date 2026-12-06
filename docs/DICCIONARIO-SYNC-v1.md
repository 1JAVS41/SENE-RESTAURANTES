# DICCIONARIO COMÚN DE CÓDIGOS COMPACTOS SENE — v1

**Versión:** 1 · **Fecha:** 2026-11-30 · **Corregido:** 2026-12-01 (F-31) · **Estado:** vigente para SENE VENTAS y SeneAdmin
**Origen:** protocolo enviado por el dueño 2026-11-30 04:03 CST
(`protocolo-codigos-compactos-seneadmin-2026-11-30.md`).
**Regla de oro:** este archivo es el contrato. Las dos apps usan los mismos
nombres, campos y versión. Si algo no está aquí, no existe en el protocolo.
Cualquier cambio sube la versión (V=2) y se acuerda con el dueño.
Aclaración 2026-12-01 (F-31): las correcciones que solo ponen el documento
al día con lo que el código ya hace, sin cambiar el formato en el cable,
se anotan en el historial y no suben a V=2 (precedente: `SI`, `MC`, `TR`,
la corrección `V` con negativos de la F-06 y `PAG` en `IE` de la F-29).
Solo un cambio de formato sube la versión, y se acuerda con el dueño.

## 1. Objetivo

SENE VENTAS transmite sus operaciones a SeneAdmin con el menor consumo
posible de solicitudes, datos y recursos del servidor.

- SeneAdmin actualiza su información **únicamente** cuando recibe y procesa
  una sincronización válida.
- Las consultas normales (abrir pantallas, buscar, revisar ventas, generar
  reportes) se resuelven **exclusivamente con la base de datos local** de
  SeneAdmin. Nunca se pide al servidor por abrir una pantalla o buscar.
- El servidor comunica novedades; SeneAdmin las recibe, las guarda y
  después trabaja localmente con ellas.

## 2. Los tres elementos

| Elemento | Significado |
|---|---|
| `[SYNC]` | Paquete de sincronización (varios eventos juntos). |
| `[EC]` | Evento compacto: una operación, con ID único. |
| `ACK` | Confirmación: qué eventos se guardaron bien y cuáles fallaron. |

Flujo: VENTAS registra la operación → la convierte en `[EC]` → la guarda
en cola pendiente → el paquete `[SYNC]` se construye con TODOS los
pendientes y se envía al servidor: al instante al abrir el turno (CA+TR),
al cerrar el turno (CC+AS), al pedir un préstamo o un consumo (PR/CO) y
al registrar o editar un trabajador (TR); el resto viaja a más tardar con
el reporte de cada 3 horas (el reporte es obligatorio: sin guardarlo no se
puede seguir vendiendo). Si el envío falla, se reintenta solo en segundo
plano con el mismo paquete (F-10). El servidor guarda el paquete y avisa
a SeneAdmin (push FCM al instante; el Worker de 15 min es solo respaldo);
SeneAdmin pide los pendientes, valida cada evento, guarda y responde
`ACK` → VENTAS deja de reenviar solo los eventos confirmados.

Si SeneAdmin no logra guardar un evento, **no lo confirma ni avanza su
cursor**. Debe poder recibirlo de nuevo sin duplicar información.

## 3. Reglas de formato (valen para todo)

- Cada línea es texto plano, un campo por línea en el encabezado, un evento
  por línea `[EC]`.
- Dentro de un `[EC]`, los campos se separan con `|` y cada campo es
  `CLAVE=valor`. El valor **nunca** contiene `|` ni saltos de línea
  (VENTAS los quita al construir el evento; máximo 120 caracteres).
- El valor se lee hasta el siguiente `|`; un `=` dentro del valor está
  permitido (se corta solo por el primer `=`).
- Dinero: pesos con **2 decimales, sin comas ni símbolo**. Ejemplos:
  `350.00`, `35.50`, `4200.00`. Nunca `$350` ni `350`.
- `TS`: fecha y hora en **milisegundos epoch** (número). Todos los eventos
  lo llevan, siempre el primero después de `T`.
- `ID`: identificador único del evento, formato `E<epoch>-<seq>` donde
  `<seq>` es un contador de 3 dígitos del teléfono. Ejemplo:
  `E1732958400000-001`. Dos eventos nunca comparten ID.
- `EMP`: identificador del trabajador (el `employeeId` de su perfil).
- `TUR`: identificador del turno (`shiftId`). Solo en eventos ligados a
  un turno (V, CA, CC, AE, AS).
- `D`: documento relacionado (folio de venta, id de registro de nómina,
  id de ticket). Es la referencia para no perder la relación entre
  movimientos.
- Campos vacíos se **omiten** (no se escribe `CLAVE=` sin valor).
- `CAJ`: saldo de caja en pesos con **2 decimales, sin comas ni
  símbolo** (mismo formato que el dinero). Viaja en TODOS los eventos
  `[EC]` cuando hay turno abierto, para que SeneAdmin sepa si la caja
  alcanza antes de autorizar un préstamo (dueño 2026-12-02 00:56
  CST). Sin turno abierto no viaja (la caja se leería como $0 y ese
  cero no es el saldo real). No va en el encabezado `[SYNC]`: el
  servidor reconstruye el encabezado y un campo ahí se perdería.
- `BATCH`: número de paquete, 6 dígitos con ceros (`000125`). Sube de
  uno en uno por cada paquete construido, aunque el anterior no tenga ACK.

## 4. Paquete [SYNC]

```
[SYNC]
V=1
FROM=VENTAS
TO=SENEADMIN
INST=976e2d2b-1a9e-4a1b-99c9-f63eed15dbed
BATCH=000125
N=3
[EC] ID=E001|T=V|...
[EC] ID=E002|T=IE|...
[EC] ID=E003|T=CA|...
[/SYNC]
```

| Campo | Significado |
|---|---|
| `V` | Versión de este diccionario. Hoy `1`. |
| `FROM` | Quien envía. `VENTAS` o `SENEADMIN` (ver §9, camino inverso). |
| `TO` | Quien recibe. `SENEADMIN` o `VENTAS`. |
| `INST` | Instalación (negocio) que envía. Se omite si no hay. |
| `BATCH` | Número del paquete (6 dígitos). |
| `N` | Cantidad de eventos `[EC]` en el paquete. |

## 5. Catálogo de eventos

| Código | Operación | Campos (después de `TS`) | Emisor en VENTAS |
|---|---|---|---|
| `V` | Venta | `D`, `P`, `TOT`, `EMP`, `TUR` | `sellTicket()` |
| `IE` | Entrada de inventario | `P`, `Q`, `EMP`, `PAG?` | Ingreso de proveedor, ajuste + |
| `IS` | Salida de inventario | `P`, `Q`, `EMP` | Ajuste − |
| `SI` * | Stock inicial | `P`, `NOM`, `PRC`, `CAT`, `STOCK` | Primer inventario |
| `MC` * | Cambio de catálogo | `P`, `PRC`, `CAT` | Cambiar precio / categoría |
| `PE` | Producto eliminado | `P` | Borrar producto (SOY PATRÓN) |
| `PD` | Producto dañado | `P`, `Q`, `M`, `D`, `EMP` | Corrección de ticket (dañado) |
| `CA` | Apertura de caja | `TUR`, `INI` | Inicio de turno |
| `CC` | Cierre de caja | `TUR`, `ESP`, `CON` | Cierre de turno |
| `AE` | Asistencia: entrada | `EMP`, `H`, `TUR` | Inicio de turno (registro) |
| `AS` | Asistencia: salida | `EMP`, `H`, `TUR`, `MOT` | Cierre de turno (registro) |
| `PR` | Préstamo a trabajador | `D`, `EMP`, `IMP`, `M` | Solicitud de préstamo |
| `AB` | Abono de préstamo | `D`, `EMP`, `IMP` | *(sin emisor: no existe abono en VENTAS)* |
| `CO` | Consumo de trabajador | `D`, `EMP`, `P`, `Q`, `IMP` | Solicitud de consumo |
| `NP` | Pago de nómina | `EMP`, `PER`, `NET` | Confirmar pago y cerrar periodo |
| `TR` * | Trabajador registrado/actualizado | `EMP`, `NOM`, `TEL`, `SUE`, `DIA`, `HOR`, `DLAB`, `FCH`, `PUE`, `ACT?` | Registrar / editar trabajador |
| `BT` | Baja de trabajador | `EMP` | Camino inverso (SeneAdmin → VENTAS) |

\* `SI` y `MC` **no estaban en los ejemplos del dueño**: se agregan en
este diccionario porque sin ellos SeneAdmin no puede conocer el stock
inicial ni los cambios de precio/categoría. Si el dueño no los quiere,
se quitan y sube la versión. `SI` **fija** la existencia (no suma);
`IE`/`IS` **suman/restan**. `TR` tampoco estaba en los ejemplos: se
agrega por orden del dueño 2026-11-30, porque sin él el perfil del
trabajador nunca sale de SENE VENTAS y SeneAdmin no puede mostrar
trabajadores, nómina ni asistencias.

## 6. Detalle y ejemplos por evento

### V — Venta

```
[EC] ID=E1732958400000-001|T=V|TS=1732958400000|D=SENE-TICKET:550e8400-e29b-41d4-a716-446655440000|P=12:2,18:1|TOT=350.00|EMP=15|TUR=08
```

- `D`: id del ticket (`SENE-TICKET:<uuid>`). Es el documento de la venta.
- `P`: productos `código:cantidad`, separados por coma. El código es el
  código de barras del producto.
- `TOT`: importe total de la venta.
- SeneAdmin registra la venta, la asocia al vendedor y al turno, y baja
  la existencia de cada producto según `P`. No se emite además un `IS`
  por la venta (sería doble).

Corrección de venta (devolución o cambio, F-06): mismo tipo `V`, mismo
`D` del ticket original, con cantidades negativas en `P` y `TOT`
negativo o cero. Devolución: `P=12:-1|TOT=-100.00` (devuelve 1 unidad
del 12 y resta $100.00 del total vendido). Cambio:
`P=12:-1,18:1|TOT=25.00` (devuelve el 12, vende el 18, la diferencia
es +$25.00; si el nuevo es más barato, `TOT` es negativo; si valen lo
mismo, `TOT=0.00`). SeneAdmin lo aplica como una venta más: ajusta la
existencia según `P` (negativo = la unidad vuelve) y suma `TOT` a sus
totales (negativo = resta). No es un tipo nuevo: el servidor solo ve `V`.

### IE — Entrada de inventario

```
[EC] ID=E1732958400000-002|T=IE|TS=1732958400000|P=12|Q=20|EMP=15
```

Ingresaron `Q` unidades del producto `P`. SeneAdmin suma a la existencia.

`PAG` (opcional): lo que se pagó al proveedor por este ingreso, en pesos
con 2 decimales (`PAG=500.00`). Solo viaja cuando se pagó algo al recibir
la mercancía; sin pago no viene el campo y SeneAdmin no inventa ningún
pago. SeneAdmin lo anota en el historial de caja, así el pago ya no
depende de que el cierre (CC) llegue bien. Un ajuste manual de existencia
(sin proveedor) nunca lleva `PAG`.

### IS — Salida de inventario

```
[EC] ID=E1732958400000-003|T=IS|TS=1732958400000|P=12|Q=3|EMP=15
```

Salieron `Q` unidades del producto `P` (ajuste manual del patrón).
SeneAdmin resta de la existencia. Las ventas **no** usan `IS` (usan `V`).

### SI — Stock inicial (fija existencia)

```
[EC] ID=E1732958400000-004|T=SI|TS=1732958400000|P=12|NOM=Coca-Cola 600ml|PRC=25.00|CAT=Bebidas|STOCK=48
```

- `STOCK`: existencia actual transmitida. SeneAdmin **pone** la existencia
  en ese valor (no suma). Sirve para el primer inventario.
- `NOM`, `PRC`, `CAT`: crean el producto en el catálogo de SeneAdmin si
  no existe.

### MC — Cambio de catálogo (precio y/o categoría)

```
[EC] ID=E1732958400000-005|T=MC|TS=1732958400000|P=12|PRC=27.00|CAT=Bebidas
```

SeneAdmin actualiza precio y categoría del producto `P` con los valores
actuales. El nombre no cambia en VENTAS, por eso no viaja aquí.

### PE — Producto eliminado

```
[EC] ID=E1732958400000-016|T=PE|TS=1732958400000|P=12
```

- `P`: código de barras del producto borrado (como en `SI`/`IS`).
- Lo emite VENTAS al borrar un producto desde SOY PATRÓN ("AGREGAR,
  MODIFICAR O ELIMINAR PRODUCTO" → "ELIMINAR PRODUCTO"). Viaja en el
  siguiente envío. SeneAdmin quita el producto de su inventario; las
  ventas ya hechas no se borran.

### PD — Producto dañado

```
[EC] ID=E1732958400000-006|T=PD|TS=1732958400000|P=18|Q=2|M=roto por golpe|D=SENE-TICKET:550e8400|EMP=15
```

- `M`: motivo en texto corto (sin `|` ni saltos de línea).
- `D`: ticket donde se detectó el daño (relación con la venta).
- SeneAdmin baja la existencia y lo anota en el historial de dañados.
- Cuando el daño se detecta al devolver un producto, VENTAS emite además
  la corrección `V` (que devuelve la unidad) y este `PD` la baja a
  dañados: el neto en existencia es cero y la unidad queda registrada.

### CA — Apertura de caja

```
[EC] ID=E1732958400000-007|T=CA|TS=1732958400000|TUR=08|INI=500.00
```

Apertura del turno `TUR` con `INI` de efectivo inicial contado.

- `TAR`: minutos de retardo al iniciar el turno (opcional, solo si llegó
  tarde). Se calcula en VENTAS con el horario fijo del trabajador (HE/TOL
  del TR): lo que la hora real de inicio pasa de la hora de entrada más
  la tolerancia. 0 o ausente = a tiempo. SeneAdmin lo muestra en el aviso
  de inicio de turno. Sin horario no hay retardo: no se manda `TAR`.

### CC — Cierre de caja

```
[EC] ID=E1732958400000-008|T=CC|TS=1732958400000|TUR=08|ESP=2350.00|CON=2300.00
```

- `ESP`: efectivo esperado (caja inicial + ventas − pagos a proveedor −
  préstamos entregados, en centavos enteros). `ESP` **puede ser
  negativo**: es aritmética, no un importe (por ejemplo, una devolución
  o un desembolso mayor que la apertura); SeneAdmin lo acepta así
  desde la F-05.
- `CON`: efectivo contado al cierre. VENTAS **sí pide el efectivo
  contado al cerrar** el turno y el `CC` lo lleva siempre que se
  capturó; solo se omite si por alguna razón no se capturó (SeneAdmin
  acepta el `CC` sin `CON`). `CON` nunca es negativo. La diferencia
  `ESP − CON` es el sobrante o faltante de caja al cierre.

### AE — Asistencia: entrada

```
[EC] ID=E1732958400000-009|T=AE|TS=1732958400000|EMP=15|H=08:02|TUR=08
```

- `H`: hora local `HH:mm` de la entrada (la hora real, nunca inventada).
- `TAR`: minutos de retardo al iniciar el turno (opcional, solo si llegó
  tarde). Mismo cálculo que en `CA`: hora real menos hora de entrada
  (HE) menos tolerancia (TOL). 0 o ausente = a tiempo. SeneAdmin lo
  muestra en el aviso de inicio de turno ("Mónica inició su turno 15
  minutos tarde") y en su registro de asistencia.
- El módulo de asistencias de SeneAdmin usa `AE`/`AS` para sus registros.

### AS — Asistencia: salida

```
[EC] ID=E1732958400000-010|T=AS|TS=1732958400000|EMP=15|H=17:05|TUR=08|MOT=fin de jornada
```

- La salida **cierra el mismo registro** que abrió su `AE` (no crea otro).
- `MOT`: motivo de cierre (opcional).

### PR — Préstamo a trabajador

```
[EC] ID=E1732958400000-011|T=PR|TS=1732958400000|D=550e8400-e29b|EMP=15|IMP=500.00|M=emergencia familiar
```

- `D`: id del registro de nómina (relación con el descuento).
- `IMP`: importe del préstamo. `M`: motivo.
- `CAJ`: saldo de caja en este momento (ver §3). Viaja en cada
  evento, también en este: con él SeneAdmin ve si la caja alcanza
  para el préstamo antes de autorizarlo. Sin turno abierto no viaja.
- El préstamo nace **en espera** en VENTAS (dueño 2026-12-02): no se
  descuenta de la nómina hasta que el patrón lo autorice con la
  decisión PR de abajo. Un préstamo en espera sí ocupa lugar en el
  límite del 50% (reservado) para que no se pueda pedir dos veces lo
  mismo; uno rechazado libera su lugar.
- El dinero **no** sale de caja al pedirlo (corrección del dueño
  2026-12-02 00:48 CST): sale solo cuando el patrón lo autoriza (ver
  la decisión PR de abajo). Al pedirlo solo se revisa que la caja
  alcance (F-04): no se puede pedir más de lo que hay en caja.

### PR — Decisión del patrón (camino inverso, SeneAdmin → VENTAS)

```
[EC] ID=E1732958400000-011|T=PR|TS=1732958400000|D=550e8400-e29b|EMP=15|R=S
[EC] ID=E1732958400000-011|T=PR|TS=1732958400000|D=550e8400-e29b|EMP=15|R=N|M=ya pidió esta semana
```

- Es el **mismo tipo `PR`** de la solicitud, reutilizado para la
  vuelta (precedente VAC/PER dentro del `TR`, punto 6: sin tipo
  nuevo y sin cambio en el servidor, que ya acepta `PR`). Lo que lo
  distingue de la solicitud es el campo `R`.
- `D`: id del préstamo que se decide (el mismo `D` de la solicitud).
  `EMP`: trabajador del préstamo. `R=S` autoriza, `R=N` rechaza.
  `M`: motivo que escribió el patrón (opcional, sobre todo al
  rechazar); se muestra al trabajador en MIS SOLICITUDES.
- VENTAS aplica la decisión solo si `D` es un préstamo que existe y
  sigue en espera: una decisión sobre un préstamo que no está, o que
  ya tenía una decisión, es ERROR (el servidor no la vuelve a
  mandar). Volver a aplicar la misma decisión deja lo mismo. Si la
  caja no alcanza al autorizar, no es ERROR: la decisión queda en
  espera y vuelve sola (ver el punto de abajo).
- Al autorizar, el préstamo se descuenta en la nómina de su semana
  (con el tope del 50% de siempre) **y el dinero sale de caja en ese
  momento**: VENTAS anota el movimiento de caja al recibir la
  autorización (corrección del dueño 2026-12-02 00:48 CST). Al
  rechazar, nunca se descuenta y no sale nada de caja.
  Los consumos (`CO`) siguen la misma regla que el préstamo (dueño
  2026-12-02 11:09 CST): ver la decisión CO de abajo. La única
  diferencia es el efectivo: un consumo no mueve caja, así que su
  decisión nunca queda en espera por caja.
- Autorización que llega tarde (decisión del dueño 2026-12-02
  01:49 CST: "No permite hasta el siguiente ciclo"): si la semana
  del préstamo ya se pagó, el préstamo queda en espera hasta el
  ciclo siguiente, y cuando llega la autorización se descuenta en
  la nómina de ESE ciclo, con el tope del 50% de ese ciclo y sin
  arrastrar nada de la semana cerrada. Al autorizar, VENTAS mueve
  el préstamo al ciclo en curso: su fecha pasa a ser el momento de
  la autorización y su periodo el ciclo en curso (si se pidió y se
  autorizó en la misma semana, no se mueve nada y se queda su fecha
  de pedido). En MIS SOLICITUDES y en MI NÓMINA la fecha que se ve
  es la del ciclo en que se descuenta. SeneAdmin no autoriza si la
  semana ya se pagó: ese bloqueo vive del lado SeneAdmin.
- Caja insuficiente al autorizar (decisión del dueño 2026-12-02
  00:56 CST, corrige la anterior): si entre el pedido y la
  autorización la caja bajó y ya no alcanza para el préstamo, VENTAS
  NO marca APROBADO, NO saca dinero y NO confirma la decisión: el
  préstamo sigue en espera y la decisión vuelve a bajar sola en el
  próximo pull, hasta que haya caja. La decisión no va en OK ni en
  ERROR del ACK (ver §7): lo que no va en ninguna de las dos listas
  sigue pendiente en el servidor y se vuelve a mandar. Sin turno
  abierto la caja se lee como $0 y la autorización espera igual.
  Un APROBADO sin entregar ya no es un flujo: solo queda como resto
  de que el teléfono se apague justo entre guardar APROBADO y anotar
  el movimiento de caja, o de que ese movimiento no se pueda anotar
  por error; así se ve en MIS SOLICITUDES ("APROBADA · El dinero aún
  no se entregó.").

### AB — Abono de préstamo

```
[EC] ID=E1732958400000-012|T=AB|TS=1732958400000|D=550e8400-e29b|EMP=15|IMP=100.00
```

Abono de `IMP` al préstamo `D` del empleado. **Sin emisor en VENTAS
hoy**: la app no tiene flujo de abono (los préstamos se liquidan al
cerrar el periodo con `NP`). Cuando exista el flujo, emite `AB`.

### CO — Consumo de trabajador

```
[EC] ID=E1732958400000-013|T=CO|TS=1732958400000|D=550e8400-e29b|EMP=15|P=12|Q=1|IMP=35.00
```

El empleado consumió `Q` unidades del producto `P` por `IMP`.

- El consumo nace **en espera** en VENTAS (dueño 2026-12-02
  11:09 CST, misma regla que el préstamo): no se descuenta de la
  nómina hasta que el patrón lo autorice con la decisión CO de
  abajo. Un consumo en espera sí ocupa lugar en el límite del 50%
  (reservado); uno rechazado libera su lugar.
- El producto sale del inventario **al pedirlo**, no al autorizar:
  en VENTAS el stock baja en el momento de confirmar el consumo y
  el trabajador ya se lleva el producto. La autorización solo
  decide si se descuenta de la nómina. SeneAdmin baja la existencia
  al recibir la solicitud.
- `CAJ`: el saldo de caja también viaja en este evento (ver §3),
  como en todos, pero la regla de caja NO aplica al consumo: un
  consumo es producto, no dinero de caja.

### CO — Decisión del patrón (camino inverso, SeneAdmin → VENTAS)

```
[EC] ID=E1732958400000-013|T=CO|TS=1732958400000|D=550e8400-e29b|EMP=15|R=S
[EC] ID=E1732958400000-013|T=CO|TS=1732958400000|D=550e8400-e29b|EMP=15|R=N|M=no había permiso
```

- Es el **mismo tipo `CO`** de la solicitud, reutilizado para la
  vuelta (precedente VAC/PER dentro del `TR`, punto 6: sin tipo
  nuevo y sin cambio en el servidor, que ya acepta `CO`). Lo que lo
  distingue de la solicitud es el campo `R`.
- `D`: id del consumo que se decide (el mismo `D` de la solicitud).
  `EMP`: trabajador del consumo. `R=S` autoriza, `R=N` rechaza.
  `M`: motivo que escribió el patrón (opcional, sobre todo al
  rechazar); se muestra al trabajador en MIS SOLICITUDES.
- VENTAS aplica la decisión solo si `D` es un consumo que existe y
  sigue en espera: una decisión sobre un consumo que no está, o que
  ya tenía una decisión, es ERROR (el servidor no la vuelve a
  mandar). Volver a aplicar la misma decisión deja lo mismo. Un CO
  sin `R` no es una decisión: es la solicitud, que nunca debe bajar
  por el camino inverso, y es ERROR.
- Al autorizar, el consumo se descuenta en la nómina de su semana
  (con el tope del 50% de siempre). Al rechazar, nunca se descuenta.
  La caja no se revisa y la decisión nunca queda en espera por caja:
  un consumo es producto, no dinero de caja.
- Autorización que llega tarde (decisión del dueño 2026-12-02
  01:49 CST: "No permite hasta el siguiente ciclo", misma regla que
  el préstamo): si la semana del consumo ya se pagó, el consumo
  queda en espera hasta el ciclo siguiente, y cuando llega la
  autorización se descuenta en la nómina de ESE ciclo, con el tope
  del 50% de ese ciclo y sin arrastrar nada de la semana cerrada.
  Al autorizar, VENTAS mueve el consumo al ciclo en curso: su fecha
  pasa a ser el momento de la autorización y su periodo el ciclo en
  curso (si se pidió y se autorizó en la misma semana, no se mueve
  nada). SeneAdmin no autoriza si la semana ya se pagó: ese bloqueo
  vive del lado SeneAdmin.
- Si se rechaza, el producto VUELVE al inventario (decisión del
  dueño 2026-12-02 11:22 CST): VENTAS devuelve la misma cantidad
  del mismo producto que salió al pedirlo (el código y la cantidad
  quedan guardados en el registro del consumo al pedirlo). Solo se
  devuelve cuando el consumo pasa de PENDIENTE a RECHAZADO: si la
  misma decisión baja dos veces, la segunda no devuelve nada. Si el
  producto ya no está en el inventario (se borró después de pedir
  el consumo), no se crea ningún producto: el rechazo queda
  guardado igual y el stock queda como estaba. Un consumo pedido
  antes de este cambio no guardó el producto, así que tampoco se
  puede devolver nada. Además de volver el producto, no se
  descuenta nada en nómina.

### NP — Pago de nómina

```
[EC] ID=E1732958400000-014|T=NP|TS=1732958400000|EMP=15|PER=2026-11-01|NET=4200.00
```

- `PER`: periodo pagado (clave de periodo de nómina).
- `NET`: neto pagado. Los préstamos y consumos del periodo quedan
  liquidados con este pago (no se vuelven a descontar).

### TR — Trabajador registrado/actualizado

```
[EC] ID=E1732958400000-015|T=TR|TS=1732958400000|EMP=976e2d2b-1a9e-4a1b-99c9-f63eed15dbed|NOM=María Torres|TEL=3312345678|SUE=4800.00|DIA=7|HOR=8|DLAB=2,3,4,5,6,7|FCH=1732958400000|PUE=Auxiliar de Tienda
```

- `EMP`: id del perfil del trabajador (UUID). Es la clave: SeneAdmin
  crea el perfil si no existe o lo actualiza si ya existe (mismo `EMP`).
- `NOM`: nombre completo del trabajador.
- `TEL`: celular (solo dígitos). Opcional: se omite si no se registró.
- `SUE`: sueldo semanal en pesos con 2 decimales (en el teléfono se
  guarda en centavos, como `NET`).
- `DIA`: día de pago, número de la semana: 1=domingo … 7=sábado
  (como `Calendar`).
- `HOR`: horas por jornada (1 a 24).
- `DLAB`: días laborales, números de la semana separados por coma y
  ordenados (1=domingo … 7=sábado). Ejemplo: `2,3,4,5,6,7` = lunes
  a sábado.
- `FCH`: fecha de creación del perfil, milisegundos epoch. Al editar
  se conserva la fecha original. Si el perfil no tiene fecha guardada
  (creado antes de este cambio), VENTAS usa la evidencia más antigua
  del trabajador (su primer registro de asistencia o su configuración);
  sin evidencia no se cuentan faltas de días anteriores: son días sin
  registro, no faltas. La falta se cuenta desde lo más tarde entre la
  creación y el primer inicio de turno (decisión del dueño 2026-12-02,
  igual que SeneAdmin); los días anteriores a ese inicio son días sin
  registro, no faltas.
- `PUE`: puesto (opcional). Se omite si está vacío.
- `ACT`: activo o dado de baja, solo lo manda SeneAdmin a VENTAS
  (opcional). `1` = activo, `0` = dado de baja. Con `ACT=0` VENTAS
  guarda el trabajador como desactivado y bloquea su inicio de turno;
  con `ACT=1` lo reactiva (se quita el bloqueo). Si no viene, el estado
  no cambia.
- `HE` / `HX` / `TOL`: horario del trabajador, solo lo manda SeneAdmin
  a VENTAS (opcional). `HE` = hora de entrada (HH:mm), `HX` = hora de
  salida (HH:mm), `TOL` = tolerancia en minutos (0 a 120). VENTAS lo
  guarda y calcula con él el retardo al iniciar el turno: los minutos
  que la hora real pasa de `HE` más `TOL` viajan en el `AE` y en el `CA`
  (campo `TAR`, solo si llegó tarde).
- `PSL` / `PPH`: cambio de PIN, solo lo manda SeneAdmin a VENTAS
  (opcional, siempre juntos). `PSL` = sal (32 hex), `PPH` = hash
  PBKDF2-HmacSHA256 del PIN (64 hex), el formato en que VENTAS guarda
  el PIN. El PIN en claro **nunca** viaja. Si viene uno solo de los
  dos, o no son válidos, el TR es ERROR y no se aplica nada.
- `VAC`: vacaciones APROBADAS del trabajador (opcional; solo lo manda
  SeneAdmin a VENTAS, nunca VENTAS a SeneAdmin). Periodos
  `AAAA-MM-DD/AAAA-MM-DD` separados por coma; un solo día se escribe
  dos veces (`2026-12-24/2026-12-24`).
  Ejemplo: `VAC=2026-12-20/2026-12-27,2027-01-05/2027-01-09`.
- `PER`: permisos APROBADOS del trabajador (opcional; solo lo manda
  SeneAdmin a VENTAS). Mismo formato que `VAC`.
  Ejemplo: `PER=2026-12-24/2026-12-24`.
- `VAG`: vacaciones APROBADAS CON GOCE DE SUELDO (opcional; solo lo
  manda SeneAdmin a VENTAS, orden del dueño 2026-12-06). Subconjunto
  de `VAC`: los días que sí se pagan en la nómina, a tarifa diaria.
  Mismo formato que `VAC`. Ejemplo: `VAG=2026-12-20/2026-12-27`.
- `PEG`: permisos APROBADOS CON GOCE DE SUELDO (opcional; solo lo
  manda SeneAdmin a VENTAS, orden del dueño 2026-12-06). Subconjunto
  de `PER`: los días que sí se pagan en la nómina, a tarifa diaria.
  Mismo formato que `VAC`. Ejemplo: `PEG=2026-12-24/2026-12-24`.
- Sin `VAG` (SeneAdmin viejo), todas las vacaciones se pagan, como
  antes; sin `PEG`, ningún permiso se paga, como antes. `VAG`/`PEG`
  con el valor `-` significa "ninguno con goce".
- `VAC`/`PER` con el valor `-` significa "sin nada aprobado" (lista
  vacía). Cada `TR` de SeneAdmin trae la lista COMPLETA de vacaciones
  y permisos aprobados de ese trabajador.
- El PIN **nunca** viaja en claro en este evento (ni en el de VENTAS
  a SeneAdmin, que no lleva `PSL`/`PPH`).
- **Dirección inversa (SeneAdmin → VENTAS):** VENTAS aplica el `TR`
  solo si `EMP` es un perfil que ya existe (un `TR` inverso nunca
  crea perfiles). Lo que viene omitido se conserva (nombre, teléfono,
  puesto, sueldo, días, fecha de creación, horario, PIN y lista de
  vacaciones/permisos). `FCH` solo se pone si el perfil no tenía
  fecha. `VAC`/`PER`: si viene al menos uno de los dos, la lista
  aprobada se reemplaza por la que trae el `TR`; si no viene ninguno,
  se conserva la guardada. Un día aprobado de vacaciones o permiso
  nunca es falta en VENTAS y no suma tiempo trabajado; si va CON GOCE
  DE SUELDO (`VAG`/`PEG`) se paga a tarifa diaria en la nómina, y si
  va SIN GOCE ese día no devenga nada (orden del dueño 2026-12-06: el
  patrón elige con o sin goce al aprobar cada permiso o vacación).
- Se emite al registrar al trabajador y al guardar su configuración
  (editar). Un `TR` nuevo no borra sus asistencias ni su nómina.
- SeneAdmin no reactiva con `TR` un perfil dado de baja.
- `ACT`: si viene, cambia el estado activo del trabajador (`0` = dado
  de baja, `1` = activo). Un trabajador dado de baja no puede iniciar
  turno en VENTAS.

### BT — Baja de trabajador

```
[EC] ID=E1732958400000-017|T=BT|TS=1732958400000|EMP=976e2d2b-1a9e-4a1b-99c9-f63eed15dbed
```

- `EMP`: id del perfil del trabajador (el mismo del `TR`).
- Solo viaja de SeneAdmin a VENTAS (camino inverso, §9): VENTAS lo
  baja con `POST /sync/pending-ventas` y lo confirma con `ACK`
  (`direction: "SENEADMIN"`).
- VENTAS desactiva el perfil, no lo borra: se conservan su historial,
  sus asistencias y su nómina, y el trabajador ya no puede iniciar
  turno (igual que `ACT=0` en el `TR`). Si el perfil no existe o ya
  está desactivado, no se rompe nada y se confirma igual.
- El servidor acepta `TR` (está en su lista `SYNC_EVENT_TYPES`) y
  SeneAdmin lo aplica (crea o actualiza el perfil). Al registrar o
  editar un trabajador el evento se envía al instante.

## 7. Confirmación ACK

El `ACK` viaja como `POST /sync/ack` (JSON) al servidor, con los mismos
campos del diseño original:

```json
{ "installation_id": "976e2d2b-1a9e-4a1b-99c9-f63eed15dbed",
  "batch": "000125",
  "ok": ["E001", "E002", "E003"],
  "error": [] }
```

Si un evento falla, su ID va en `error` y los demás en `ok`:

```json
{ "installation_id": "976e2d2b-1a9e-4a1b-99c9-f63eed15dbed",
  "batch": "000125",
  "ok": ["E001", "E002"],
  "error": ["E003"] }
```

El servidor responde `{ "ok": true, "batch": "000125",
"acked": [...], "still_pending": N }`.

- Solo se confirman los eventos guardados correctamente.
- Los que fallaron (`error`) permanecen pendientes de reintento.
- Un evento que no va en `ok` ni en `error` sigue pendiente en el
  servidor y se vuelve a mandar en el próximo pull. Así funciona la
  espera de caja al autorizar un préstamo (decisión del dueño
  2026-12-02 00:56 CST): VENTAS no confirma la autorización hasta
  que haya caja. Solo vale para préstamos: la decisión de un consumo
  nunca queda en espera por caja.
- `batch` es el número del paquete que se confirma.
- VENTAS quita de su cola solo los IDs de `ok`. Nunca borra un evento
  por haberlo enviado: solo por haber sido confirmado.
- SeneAdmin procesa cada evento una sola vez por su ID (idempotente):
  si un evento llega dos veces, la segunda no se guarda de nuevo.

## 8. Cola, cursor e idempotencia (lado VENTAS)

1. Cada evento tiene ID único; si el mismo ID llega dos veces a la cola,
   se guarda una sola vez.
2. Los eventos pendientes se conservan hasta su confirmación (aunque se
   apague el teléfono o no haya internet).
3. El paquete `[SYNC]` se construye en cada envío con **todos** los
   pendientes (no solo los de ese periodo): al instante en los casos
   de la §2, y a más tardar con el reporte de cada 3 horas.
4. Si un paquete no recibe ACK, el siguiente paquete vuelve a incluir
   sus eventos con un `BATCH` nuevo. No se pierde nada.
5. El contador de `BATCH` sube por cada paquete construido.
6. SeneAdmin procesa cada evento una sola vez por su ID (idempotente),
   con transacciones: si un evento no se guardó completo, no se
   confirma y el cursor no avanza.
7. No reenviar eventos que ya tienen confirmación.
8. Si se pierde la conexión, conservar la cola y reintentar después.

## 9. Cuándo se comunica con el servidor

Solo cuando hay necesidad real:

1. Hay eventos nuevos pendientes de enviar (al instante en los casos
   de la §2, o con el reporte de cada 3 horas para el resto).
2. Un envío falló y toca reintentarlo en segundo plano (F-10).
3. SeneAdmin tiene que recibir eventos pendientes: el servidor le avisa
   con push FCM al instante (el Worker de 15 min es solo respaldo), y
   SeneAdmin los pide con `POST /sync/pending`.
4. VENTAS tiene que recibir los cambios de SeneAdmin (camino inverso,
   punto 6): después de cada envío (apertura de turno, reporte de
   3 horas, reintentos), VENTAS pide los pendientes con
   `POST /sync/pending-ventas`, aplica cada `TR`, cada `BT` (baja de
   trabajador) y cada decisión `PR` o `CO` (autorización de préstamos
   y consumos, dueño 2026-12-02; consumos desde 2026-12-02 11:09 CST)
   y confirma con `POST /sync/ack` (con
   `direction: "SENEADMIN"`). El servidor avisa
   a VENTAS con push FCM cuando SeneAdmin sube algo (token registrado
   con `POST /sync/register-push`, `app: "VENTAS"`). Además, al abrir
   MIS SOLICITUDES el trabajador baja las decisiones nuevas en
   segundo plano para ver el estado al día.
5. Se necesita confirmar la recepción de un paquete (ACK).
6. Se requiere una operación de licencia o seguridad del servidor.

No hay botón de sincronización manual en ninguna de las dos apps: los
envíos son automáticos. La primera vez, al vincularse por QR, SeneAdmin
pide una sincronización al abrirse.

Nunca por abrir una pantalla, buscar, consultar ventas o generar un
reporte. Generar reportes no requiere conexión: se hacen con datos
locales y solo se transmiten por sincronización compacta cuando toca.

## 10. Consulta local (lado SeneAdmin, resumen)

SeneAdmin consulta siempre su base local para: ventas, productos,
existencias, dañados, movimientos, empleados, asistencias, préstamos y
abonos, consumos, nómina, caja y cortes, reportes, y búsquedas por fecha,
folio, producto o empleado. Si aún no recibió una operación nueva,
muestra los datos que ya tiene, indicando la fecha de la última
sincronización cuando sea relevante. No inventa datos cuando falta una
actualización. Los datos locales siguen disponibles sin internet.

## 11. Huecos conocidos en v1 (no se esconden)

1. **Transporte al servidor** (resuelto 2026-11-30): server-sene ya
   tiene las rutas `POST /sync/upload` (VENTAS sube el paquete),
   `POST /sync/pending` (SeneAdmin pide los pendientes),
   `POST /sync/ack` (SeneAdmin confirma) y `POST /sync/register-push`
   (SeneAdmin registra su token FCM). VENTAS construye el paquete, lo
   guarda en `SYNC-PENDIENTES/batch-NNNNNN.txt` en el teléfono como
   cola y lo envía al servidor; los eventos quedan pendientes hasta el
   ACK. El servidor además avisa a SeneAdmin con push FCM al instante.
2. **Recepción en SeneAdmin** (resuelto 2026-11-30): SeneAdmin ya
   interpreta `[EC]`, valida cada evento (`SeneSyncProtocol`), lo
   guarda (`SeneSyncApplier`, idempotente por ID) y responde `ACK`
   por `POST /sync/ack`.
3. **AB sin emisor**: VENTAS no tiene flujo de abono de préstamo.
4. **CON no capturado** (resuelto): VENTAS sí pide el efectivo contado
   al cerrar el turno y el `CC` lleva `CON` (§6).
5. **Restaurar inventario desde TXT**: reponer el inventario desde un
   TXT no emite `SI` todavía (solo el primer inventario lo emite).
6. **Sincronización manual**: no hay botón de sync manual en ninguna
   de las dos apps (por diseño: los envíos son automáticos, al
   instante o cada 3 horas, con reintento solo).
7. **Camino inverso** (resuelto 2026-12-02, punto 6): SeneAdmin manda
   cambios de perfil a VENTAS con el mismo `TR` (paquete `FROM=
   SENEADMIN`, `TO=VENTAS`, cola por dirección en el servidor,
   `POST /sync/pending-ventas` y `ACK` con dirección). El `TR`
   inverso lleva además `HE`/`HX`/`TOL` (horario), `PSL`/`PPH`
   (cambio de PIN como sal+hash) y `VAC`/`PER` (vacaciones y permisos
   aprobados, lista completa). VENTAS bloquea el inicio de turno en
   esos días y no los cuenta como falta. Falta el aviso instantáneo
   a VENTAS por push FCM: VENTAS no tiene Firebase registrado
   (`com.sene.ventas` no está en el proyecto de Firebase), así que
   la bajada hoy ocurre tras cada envío; registrar la app en la
   consola de Firebase es un paso pendiente fuera del código.

## 12. Pruebas obligatorias (protocolo §11)

La lista completa del protocolo, con el estado en este PR (lado VENTAS):

| Prueba | Estado |
|---|---|
| Abrir inventario no genera solicitud al servidor | Sí: VENTAS no envía nada al abrir pantallas (por diseño; sin código de envío en esas rutas). |
| Buscar un producto no genera solicitud | Sí: igual que arriba. |
| Consultar ventas no vuelve a descargar las ventas | Sí: las ventas se leen del almacenamiento local. |
| Generar reportes no requiere conexión | Sí: el reporte se genera local; el paquete solo se guarda. |
| Recibir un paquete actualiza los datos locales | Sí: SeneAdmin valida, aplica y guarda cada evento (`SeneSyncApplier`) y confirma con ACK. |
| Recibir dos veces el mismo evento no duplica | Sí en ambas: VENTAS `dedupeAdd` probado en `SeneSyncTest`; SeneAdmin es idempotente por ID (guarda los últimos 1000 IDs) y el servidor ignora eventos ya guardados por `event_id`. |
| Un evento fallido permanece pendiente | Sí: `applyAckToList` probado en `SeneSyncTest` (solo se quitan los `OK`). |
| Al recuperar internet, se reintentan los pendientes | Sí: `SyncRetryWorker` reenvía el mismo paquete en segundo plano con espera creciente, solo con internet; no reintenta si la licencia no está vigente, el negocio no existe o el paquete es inválido. |
| Los datos locales siguen disponibles sin internet | Sí: todo (cola, paquetes, reportes) es local. |
| Los cambios nuevos llegan por sync y quedan registrados | Sí en código (subida → push → recepción → aplicación → ACK); prueba en vivo en teléfono real pendiente: el sync está parado desde que se borraron las licencias el 2026-12-01, hasta que cada negocio pida una licencia nueva. |

No se da por terminado el sistema solo porque existan los códigos: falta
demostrar el envío, recepción, interpretación, almacenamiento,
confirmación y consulta local en vivo.

## 13. Historial

- **v1 (2026-11-30):** versión inicial. 14 tipos de evento (12 del
  protocolo del dueño + `SI` y `MC` agregados y marcados). Cola local,
  paquete cada 3 horas, ACK por IDs, idempotencia por ID.
- **v1 + `TR` (2026-11-30):** tipo 15, `TR` (perfil de trabajador:
  `EMP`, `NOM`, `TEL`, `SUE`, `DIA`, `HOR`, `DLAB`, `FCH`, `PUE`),
  agregado a v1 sin subir a V=2, como `SI` y `MC`, por orden del dueño:
  sin él el perfil nunca salía de SENE VENTAS. El servidor acepta `TR`
  (`SYNC_EVENT_TYPES` en `server-sene/worker.js`); SeneAdmin lo aplica
  con el mismo contrato.
- **v1 + camino inverso (2026-12-02, punto 6):** el `TR` también viaja
  de SeneAdmin a VENTAS (mismo contrato, `FROM=SENEADMIN`,
  `TO=VENTAS`): VENTAS lo aplica si el perfil ya existe y conserva
  lo omitido. Campos nuevos opcionales en el `TR` inverso: `HE`/`HX`/
  `TOL` (horario), `PSL`/`PPH` (cambio de PIN como sal+hash, nunca en
  claro) y `VAC`/`PER` (vacaciones y permisos aprobados, lista
  completa; `-` = sin nada aprobado). Sin subir a V=2 (campos
  opcionales, los lectores viejos los ignoran) y sin cambios en el
  servidor (el servidor solo revisa `ID`, tipo `TR` y `TS`). VENTAS
  baja los pendientes con `POST /sync/pending-ventas` tras cada envío
  y confirma con `ACK` (`direction: "SENEADMIN"`). Un día aprobado de
  vacaciones o permiso nunca es falta en VENTAS y no suma tiempo
  trabajado; el permiso no se paga pero no se marca como falta.
- **v1 + `PE`, `BT` y `ACT` (2026-12-02):** tipo `PE` (producto
  eliminado: `P`, lo emite VENTAS al borrar desde SOY PATRÓN, viaja en
  el siguiente envío) y tipo `BT` (baja de trabajador: `EMP`, solo de
  SeneAdmin a VENTAS por el camino inverso; VENTAS desactiva el perfil
  sin borrarlo y bloquea su inicio de turno). Campo opcional `ACT` en
  el `TR` inverso (`1` = activo, `0` = dado de baja, mismo bloqueo).
  Sin subir a V=2 (tipos nuevos que los lectores viejos no emiten y un
  campo opcional que los lectores viejos ignoran).
- **v1 + correcciones 2026-12-01 (F-31):** el documento decía cosas
  viejas y se puso al día sin subir a V=2 (nada cambia en el cable):
  el `CC` sí lleva `CON` y `ESP` puede ser negativo; el `ACK` viaja
  como `POST /sync/ack` (JSON); el transporte `/sync` está en vivo
  (`upload`, `pending`, `ack`, `register-push`) con push FCM al
  instante; SeneAdmin ya valida, aplica y confirma; los envíos
  inmediatos (apertura, cierre, préstamo/consumo, trabajador) y el
  reintento solo (F-10) quedan escritos; las pruebas de la §12 se
  actualizan a su estado real. Ya estaban en v1 desde antes: la
  corrección `V` con cantidades negativas (F-06) y `PAG` en `IE`
  (F-29).
- **v1 + autorización de préstamos (2026-12-02, dueño):** el préstamo
  nace en espera en VENTAS y solo descuenta cuando SeneAdmin lo
  autoriza. La decisión viaja como `PR` con `R=S`/`R=N` por el mismo
  camino inverso (`FROM=SENEADMIN`, `POST /sync/pending-ventas`,
  `ACK` con dirección), sin tipo nuevo y sin cambio en el servidor
  (el servidor solo revisa `ID`, tipo `PR` y `TS`, y `PR` ya estaba
  en su lista). VENTAS muestra el estado en MIS SOLICITUDES
  (EN ESPERA / APROBADA / RECHAZADA) y en MI NÓMINA. El dinero sale
  de caja solo al autorizar (corrección del dueño 2026-12-02 00:48
  CST): al pedirlo no sale nada, y si se rechaza no sale nada.
- **v1 + caja insuficiente al autorizar (2026-12-02 00:56 CST,
  decisión del dueño "Si", corrige la de las 00:54 CST):** si al
  autorizar la caja no alcanza, SeneAdmin muestra un aviso y NO
  permite autorizar hasta que haya caja; del lado VENTAS la
  autorización que llega sin caja suficiente NO se marca APROBADO,
  NO saca dinero y NO se confirma: el préstamo sigue en espera y la
  decisión vuelve a bajar sola en el próximo pull (no va en OK ni en
  ERROR del ACK). El saldo de caja viaja en cada evento `[EC]` como
  campo `CAJ` (pesos con 2 decimales, mismo formato que `IMP`), solo
  con turno abierto; sin turno no viaja. Un APROBADO sin entregar ya
  no es un flujo diseñado: solo queda como resto de un apagado a
  mitad de escritura (o de un error al anotar el movimiento).
  OJO: la APK con este cambio debe estar instalada ANTES de que
  SeneAdmin empiece a mandar decisiones, porque una decisión que baja
  a un teléfono sin este cambio cae en ERROR y el servidor no la
  vuelve a mandar.
- **v1 + autorización que llega tarde (2026-12-02 01:49 CST,
  decisión del dueño "No permite hasta el siguiente ciclo"):** si
  la semana del préstamo ya se pagó, el préstamo queda en espera
  hasta el ciclo siguiente, y cuando llega la autorización se
  descuenta en la nómina de ESE ciclo, con el tope del 50% de ese
  ciclo y sin arrastrar nada de la semana cerrada. Al autorizar,
  VENTAS mueve el préstamo al ciclo en curso (su fecha pasa a ser
  el momento de la autorización); si se pidió y se autorizó en la
  misma semana, no se mueve nada. El bloqueo de no autorizar con
  la semana ya pagada vive del lado SeneAdmin.
- **v1 + autorización de consumos (2026-12-02 11:09 CST, decisión
  del dueño: los consumos siguen la misma regla que los
  préstamos):** el consumo nace en espera en VENTAS y solo
  descuenta cuando SeneAdmin lo autoriza. La decisión viaja como
  `CO` con `R=S`/`R=N` por el mismo camino inverso, sin tipo nuevo
  y sin cambio en el servidor (el servidor solo revisa `ID`, tipo
  `CO` y `TS`, y `CO` ya estaba en su lista). VENTAS muestra el
  estado en MIS SOLICITUDES (EN ESPERA / APROBADA / RECHAZADA) y
  en MI NÓMINA, igual que el préstamo. La caja NO aplica al
  consumo (es producto, no dinero) y su decisión nunca queda en
  espera por caja. El producto sale del inventario al pedirlo, no
  al autorizar: la autorización solo decide el descuento en nómina,
  y si se rechaza el producto vuelve al inventario (decisión del
  dueño 2026-12-02 11:22 CST: misma cantidad del mismo producto;
  si el producto ya no está, no se crea ninguno). Un
  consumo autorizado tarde se mueve al ciclo en curso, igual que
  un préstamo. OJO: la APK con este cambio debe estar instalada
  ANTES de que SeneAdmin empiece a mandar decisiones CO, igual que
  con las PR.
