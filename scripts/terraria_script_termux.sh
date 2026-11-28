#!/data/data/com.termux/files/usr/bin/bash
# ═══════════════════════════════════════════════════
#   TERRARIA SERVER INSTALLER PARA TERMUX
#   Servidor dedicado + playit.gg (sin port forwarding)
# ═══════════════════════════════════════════════════
#
# Uso:  bash terraria-installer.sh [opciones]   (ver --help)
#
# Notas de diseño:
#   * Los scripts generados se escriben con heredoc entre comillas y tokens
#     @@TOKEN@@ (ver emitir). Así ningún $ del código generado puede
#     expandirse por accidente al instalar.
#   * El script es reanudable: cada paso se salta si ya está hecho y la
#     descarga continúa si se cortó.
#   * Los errores que dejan al usuario sin salida llevan un 'hint' con la
#     acción concreta que puede teclear.

set -uo pipefail

# ── Configuración ──────────────────────────────────
TERRARIA_FULL="1.4.5.8"
TERRARIA_VERSION="${TERRARIA_FULL//./}"        # derivado: 1.4.5.8 -> 1458
PASOS_TOTAL=5
PASO_ACTUAL=0
MIRROR_URL="https://packages-cf.termux.dev/apt/termux-main"
LOG_FILE="$HOME/terraria-install.log"
SERVER_LOG="$HOME/terraria-server.log"
MIN_SPACE_MB=1500
PLAYIT_OK=0
SERVER_OK=0
SERVER_SCRIPT_DIR="$HOME/terraria-server-script-for-termux"
CONFIG_FILE="$HOME/terraria-serverconfig.txt"
WORLDS_DIR="$HOME/.local/share/Terraria/Worlds"
SERVER_DIR="$HOME/$TERRARIA_VERSION"
SERVER_EXE="$SERVER_DIR/Linux/TerrariaServer.exe"
RUNNER="$HOME/.terraria-run.sh"
# El nombre debe coincidir con el basename de la URL, que es lo que wget
# deriva al usar -P (necesario para que -c pueda reanudar de verdad).
ZIP_FILE="$HOME/terraria-server-${TERRARIA_VERSION}.zip"
PREFIX="${PREFIX:-/data/data/com.termux/files/usr}"

export LANG="${LANG:-en_US.UTF-8}"

# ── Colores ────────────────────────────────────────
if [ -t 1 ]; then
    GREEN='\033[0;32m'; LGREEN='\033[1;32m'
    YELLOW='\033[1;33m'; RED='\033[0;31m'
    CYAN='\033[0;36m'; BLUE='\033[0;34m'
    BOLD='\033[1m'; DIM='\033[2m'; NC='\033[0m'
else
    GREEN=''; LGREEN=''; YELLOW=''; RED=''
    CYAN=''; BLUE=''; BOLD=''; DIM=''; NC=''
fi

# ═══════════════════════════════════════════════════
#   LOGGING Y MENSAJES
# ═══════════════════════════════════════════════════

log()  { printf '[%s] %s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "$*" >> "$LOG_FILE" 2>/dev/null; return 0; }

ok()   { echo -e "  ${GREEN}✓${NC} $1";  log "OK: $1";    return 0; }
info() { echo -e "  ${CYAN}·${NC} $1";  log "INFO: $1";   return 0; }
warn() { echo -e "  ${YELLOW}!${NC} $1"; log "WARN: $1";   return 0; }
err()  { echo -e "  ${RED}✗${NC} $1";  log "ERROR: $1";  return 0; }
paso() { echo -e "  ${DIM}›${NC} $1";  log "PASO: $1";   return 0; }

# Acción concreta para salir de un error. Sin esto, un fallo es un callejón.
hint() { echo -e "  ${DIM}→ $1${NC}"; log "HINT: $1"; return 0; }

seccion() {
    PASO_ACTUAL=$((PASO_ACTUAL + 1))
    echo ""
    echo -e "${BOLD}${CYAN}[${PASO_ACTUAL}/${PASOS_TOTAL}]${NC} ${BOLD}$1${NC}"
}

# ═══════════════════════════════════════════════════
#   TRAPS
# ═══════════════════════════════════════════════════

_cleaning=0
cleanup() {
    local code="${1:-0}"
    [ "$_cleaning" = "1" ] && return 0
    _cleaning=1
    # El ZIP NO se borra aquí: si el proceso se cortó, es justo lo que
    # permite reanudar la descarga al volver a ejecutar.
    if [ "$code" -ne 0 ] && [ "$code" -ne 130 ] && [ "$code" -ne 143 ] && [ "$code" -ne 129 ]; then
        echo ""
        err "Instalación interrumpida (código $code)."
        hint "Log completo: $LOG_FILE"
        hint "Vuelve a ejecutar el script: continúa donde lo dejó."
    fi
    log "Salida con código $code"
    return 0
}
trap 'cleanup $?' EXIT

on_signal() {
    local code="${1:-130}"
    echo ""
    warn "Cancelado por el usuario."
    if [ -f "$ZIP_FILE" ]; then
        hint "La descarga parcial se conserva ($ZIP_FILE): al reanudar sigue donde se quedó."
    else
        hint "Vuelve a ejecutar el script para continuar donde lo dejó."
    fi
    exit "$code"
}
trap 'on_signal 130' INT
trap 'on_signal 143' TERM
trap 'on_signal 129' HUP

# ═══════════════════════════════════════════════════
#   UTILIDADES
# ═══════════════════════════════════════════════════

# Solo responde si hay terminal real: con stdin por tubería (curl | bash)
# un 'read' se comería las siguientes líneas del propio script.
# Por defecto todo el que llama asume 'n' si se agota el tiempo: se dice.
preguntar_si_no() {
    local prompt="$1" timeout="${2:-60}" r=""
    [ -t 0 ] || return 1
    if ! read -t "$timeout" -r -p "  $prompt (s/n): " r; then
        echo -e "\n  ${DIM}(sin respuesta en ${timeout}s: se toma 'n')${NC}"
        return 1
    fi
    case "$r" in
        s|S|si|Si|SI|sí|Sí|SÍ|y|Y|yes|Yes|YES) return 0 ;;
        *) return 1 ;;
    esac
}

human_size() {
    local b="$1"
    if command -v numfmt >/dev/null 2>&1; then
        numfmt --to=iec "$b" 2>/dev/null || echo "${b} B"
    elif [ "$b" -ge 1048576 ]; then
        echo "$(( b / 1048576 )) MB"
    elif [ "$b" -ge 1024 ]; then
        echo "$(( b / 1024 )) KB"
    else
        echo "$b B"
    fi
}

espacio_libre_mb() {
    local ruta="$1" kb="" libres tam_bloque
    # -P: formato POSIX (evita que el nombre del FS parta la línea)
    kb=$(df -Pk "$ruta" 2>/dev/null | awk 'END {print $4}')
    if ! [[ "$kb" =~ ^[0-9]+$ ]] || [ "$kb" -eq 0 ]; then
        # stat de SISTEMA de ficheros: %a = bloques libres, %S = tamaño de bloque
        libres=$(stat -f -c '%a' "$ruta" 2>/dev/null)
        tam_bloque=$(stat -f -c '%S' "$ruta" 2>/dev/null)
        if [[ "${libres:-}" =~ ^[0-9]+$ ]] && [[ "${tam_bloque:-}" =~ ^[0-9]+$ ]]; then
            kb=$(( libres * tam_bloque / 1024 ))
        else
            kb=""
        fi
    fi
    if [[ "$kb" =~ ^[0-9]+$ ]] && [ "$kb" -gt 0 ]; then
        echo $(( kb / 1024 ))
    fi
    return 0
}

hay_red() {
    local destino="${1:-github.com}" t=""
    command -v timeout >/dev/null 2>&1 && t="timeout 10"
    # Bash abre /dev/tcp; no hace falta ningún paquete.
    $t bash -c 'exec 3<>/dev/tcp/"$1"/443' _ "$destino" 2>/dev/null
}

limpiar_pantalla() { [ -n "${TERM:-}" ] && clear 2>/dev/null; return 0; }

# Escapa metacaracteres del reemplazo de sed (para emitir).
sed_esc() { printf '%s' "$1" | sed 's/[&|\\]/\\&/g'; }

# Escribe un script generado: heredoc ENTRE COMILLAS + sustitución de tokens.
# Así los $ del código generado nunca se expanden al instalar.
emitir() {
    local dst="$1"
    sed -e "s|@@SCRIPT_DIR@@|$(sed_esc "$SERVER_SCRIPT_DIR")|g" \
        -e "s|@@SERVER_EXE@@|$(sed_esc "$SERVER_EXE")|g" \
        -e "s|@@CONFIG_FILE@@|$(sed_esc "$CONFIG_FILE")|g" \
        -e "s|@@WORLDS_DIR@@|$(sed_esc "$WORLDS_DIR")|g" \
        -e "s|@@SERVER_LOG@@|$(sed_esc "$SERVER_LOG")|g" \
        -e "s|@@RUNNER@@|$(sed_esc "$RUNNER")|g" \
        -e "s|@@FULL_VERSION@@|$(sed_esc "$TERRARIA_FULL")|g" \
        -e "s|@@VERSION@@|$(sed_esc "$TERRARIA_VERSION")|g" \
        > "$dst"
}

paquete_instalado() {
    local p="$1"
    command -v "$p" >/dev/null 2>&1 && return 0
    if command -v dpkg-query >/dev/null 2>&1; then
        dpkg-query -W -f='${Status}' "$p" 2>/dev/null | grep -q "install ok installed" && return 0
    fi
    pkg list-installed 2>/dev/null | grep -q "^${p}/" && return 0
    return 1
}

asegurar_repo_tur() {
    pkg list-installed 2>/dev/null | grep -q "^tur-repo/" && return 0
    paso "Añadiendo TUR (termux-user-repository)..."
    if ! pkg install -y tur-repo >>"$LOG_FILE" 2>&1; then
        return 1
    fi
    pkg update -y >>"$LOG_FILE" 2>&1 || warn "No se pudieron refrescar los índices tras añadir TUR."
    return 0
}

# Intenta instalar; si el paquete no está en los repos actuales, añade TUR
# (donde viven 'mono' y 'playit') y reintenta una vez.
instalar_paquete() {
    local paquete="$1" rc
    pkg install -y "$paquete" >>"$LOG_FILE" 2>&1
    rc=$?
    [ "$rc" -eq 0 ] && return 0
    asegurar_repo_tur || return 1
    pkg install -y "$paquete" >>"$LOG_FILE" 2>&1
    return $?
}

actualizar_indices() {
    local rc
    paso "Actualizando repositorios..."
    pkg update -y >>"$LOG_FILE" 2>&1
    rc=$?
    return "$rc"
}

aplicar_mirror() {
    local f="$PREFIX/etc/apt/sources.list" antes despues
    [ -f "$f" ] || return 0
    [ -f "$f.bak" ] || cp "$f" "$f.bak" 2>/dev/null
    antes=$(grep -E '^deb ' "$f" | head -n 1)
    # Solo cambia la URL: respeta opciones tipo [arch=...] y los componentes.
    sed -i -E "s|^deb (\[[^]]+\] )?https?://[^ ]+ |deb \1${MIRROR_URL} |" "$f"
    despues=$(grep -E '^deb ' "$f" | head -n 1)
    if [ "$antes" != "$despues" ]; then
        info "Mirror cambiado (copia de seguridad en $f.bak)"
    fi
    return 0
}

leer_puerto() {
    local p=""
    [ -f "$CONFIG_FILE" ] && p=$(grep -E '^port=' "$CONFIG_FILE" | cut -d= -f2- | tr -d '\r')
    if [[ "${p:-}" =~ ^[0-9]+$ ]]; then echo "$p"; else echo "7777"; fi
}

# Cómo invocar de nuevo este mismo script (funciona aunque se pipee con curl).
nombre_propio() {
    if [ -n "${BASH_SOURCE[0]:-}" ] && [ -f "${BASH_SOURCE[0]}" ]; then
        echo "./$(basename "${BASH_SOURCE[0]}")"
    else
        echo "bash terraria-installer.sh"
    fi
}

# ═══════════════════════════════════════════════════
#   BANNER Y AYUDA
# ═══════════════════════════════════════════════════

banner() {
    limpiar_pantalla
    echo ""
    echo -e "  ${BOLD}${CYAN}TERRARIA SERVER INSTALLER${NC}"
    echo -e "  ${DIM}Termux / Android · servidor ${TERRARIA_FULL}${NC}"
}

mostrar_ayuda() {
    cat <<EOF
Uso: $0 [opciones]

Instala el servidor dedicado de Terraria ${TERRARIA_FULL} en Termux,
junto con playit.gg para juego en línea sin port forwarding.

Se puede volver a ejecutar en cualquier momento: cada paso ya hecho
se salta y una descarga cortada continúa donde se quedó.

Opciones:
    -h, --help      Muestra esta ayuda y sale.
    -v, --version   Muestra información del instalador.
    --no-playit     Omite la instalación de playit.gg.
    --no-tmux       No instala tmux (solo modo simple).
    --uninstall     Desinstala lo que creó este script.
    --purge         Con --uninstall, borra además mundos, configs y logs.

Comando principal tras la instalación:
    tmanage         Menú interactivo: arrancar, parar, guardar,
                    mundos, jugadores, configuración. Todo desde ahí.

Comandos avanzados (para scripting o control directo):
    tserver             Arranca solo el servidor (sin playit).
    tconfig             Editor de configuración.
    iniciar_terraria.sh        Arranca todo en primer plano.
    iniciar_terraria_tmux.sh   Arranca todo en tmux.
    playit-cli status          Estado del túnel de playit.

Requisitos:
    * Al menos ${MIN_SPACE_MB} MB libres (Mono ocupa bastante).
    * Android 7.0 o superior.

Logs: $LOG_FILE (instalación) · $SERVER_LOG (consola del servidor)
EOF
}

# ═══════════════════════════════════════════════════
#   DESINSTALADOR
# ═══════════════════════════════════════════════════

desinstalar() {
    local purge="${1:-0}"
    local archivos=() descripciones=() enlaces=() f i fish link conf="" repetido

    for f in "$HOME"/1[0-9][0-9][0-9]/; do
        [ -d "$f" ] || continue
        [ -f "$f/Linux/TerrariaServer.exe" ] || continue
        archivos+=("${f%/}")
        descripciones+=("Servidor Terraria $(basename "${f%/}")")
    done

    # Una extracción a medias no trae el .exe y se quedaba fuera del listado.
    if [ -d "$SERVER_DIR" ]; then
        repetido=0
        for f in "${archivos[@]}"; do [ "$f" = "$SERVER_DIR" ] && repetido=1; done
        if [ "$repetido" = "0" ]; then
            archivos+=("$SERVER_DIR")
            descripciones+=("Restos de la instalación (incompleta)")
        fi
    fi

    if [ -d "$SERVER_SCRIPT_DIR" ]; then
        archivos+=("$SERVER_SCRIPT_DIR"); descripciones+=("Comandos tmanage, tserver y tconfig")
    fi
    if [ -e "$RUNNER" ]; then
        archivos+=("$RUNNER"); descripciones+=("Runner (wake-lock + playit)")
    fi
    if [ -e "$HOME/iniciar_terraria.sh" ]; then
        archivos+=("$HOME/iniciar_terraria.sh"); descripciones+=("Script de arranque simple")
    fi
    if [ -e "$HOME/iniciar_terraria_tmux.sh" ]; then
        archivos+=("$HOME/iniciar_terraria_tmux.sh"); descripciones+=("Script de arranque en tmux")
    fi
    if [ -e "$ZIP_FILE" ]; then
        archivos+=("$ZIP_FILE"); descripciones+=("Descarga del servidor")
    fi

    for link in "$PREFIX/bin/tmanage" "$PREFIX/bin/tserver" "$PREFIX/bin/tconfig"; do
        if [ -L "$link" ] && [ "$(readlink "$link")" = "$SERVER_SCRIPT_DIR/$(basename "$link")" ]; then
            enlaces+=("$link")
        fi
    done

    echo ""
    echo -e "${BOLD}${CYAN}Desinstalando Terraria Server${NC}"
    echo ""

    # Pedir confirmación para un vacío solo confunde.
    if [ ${#archivos[@]} -eq 0 ] && [ ${#enlaces[@]} -eq 0 ]; then
        echo "  No hay nada que desinstalar."
        echo ""
        return 0
    fi

    echo -e "  ${YELLOW}Se eliminarán:${NC}"
    echo ""
    for i in "${!archivos[@]}"; do
        echo -e "    ${descripciones[$i]}"
        echo -e "      ${DIM}${archivos[$i]}${NC}"
    done

    if [ ${#enlaces[@]} -gt 0 ]; then
        echo ""
        echo -e "  ${YELLOW}Enlaces de comandos:${NC}"
        for link in "${enlaces[@]}"; do
            echo -e "    ${DIM}$link${NC}"
        done
    fi

    if [ "$purge" = "1" ]; then
        echo ""
        echo -e "  ${RED}${BOLD}--purge también borrará (IRRECUPERABLE):${NC}"
        echo -e "    Mundos guardados      ${DIM}$WORLDS_DIR${NC}"
        echo -e "    Config del servidor   ${DIM}$CONFIG_FILE${NC}"
        echo -e "    Config de playit      ${DIM}$HOME/.config/playit_gg/${NC}"
        echo -e "    Logs                  ${DIM}$LOG_FILE · $SERVER_LOG${NC}"
    else
        echo ""
        echo -e "  ${YELLOW}NO se eliminan:${NC}"
        echo -e "    Mundos guardados      ${DIM}$WORLDS_DIR${NC}"
        echo -e "    Config del servidor   ${DIM}$CONFIG_FILE${NC}"
        echo -e "    Config de playit      ${DIM}$HOME/.config/playit_gg/${NC}"
        echo -e "    Logs                  ${DIM}$LOG_FILE · $SERVER_LOG${NC}"
    fi
    echo ""

    if [ "$purge" = "1" ]; then
        [ -t 0 ] || { err "--purge necesita una terminal interactiva."; return 1; }
        read -r -p "  Escribe ELIMINAR para confirmar: " conf || return 1
        [ "$conf" = "ELIMINAR" ] || { info "Cancelado."; return 0; }
    else
        [ -t 0 ] || { err "La desinstalación necesita una terminal interactiva para confirmar."; return 1; }
        preguntar_si_no "¿Confirmar la desinstalación?" 30 || { info "No se confirmó: cancelado."; return 0; }
    fi

    echo ""
    command -v pkill >/dev/null 2>&1 && {
        pkill -x playitd              2>/dev/null
        pkill -x playit               2>/dev/null
        pkill -x playit-cli           2>/dev/null
        pkill -f "TerrariaServer.exe" 2>/dev/null
    }
    command -v tmux >/dev/null 2>&1 && {
        tmux kill-session -t terraria 2>/dev/null
        tmux kill-session -t playitd  2>/dev/null
    }

    for f in "${archivos[@]}"; do
        [ -e "$f" ] && rm -rf "$f" && ok "Eliminado: $f"
    done

    # Solo borra los enlaces si son nuestros (comprobado con readlink).
    for link in "${enlaces[@]}"; do
        rm -f "$link" && ok "Eliminado: $link"
    done

    # Limpieza de instalaciones antiguas que metían el PATH a mano.
    for rc in "$HOME/.bashrc" "$HOME/.zshrc"; do
        [ -f "$rc" ] || continue
        if grep -qF "$SERVER_SCRIPT_DIR" "$rc" 2>/dev/null; then
            cp "$rc" "$rc.bak-terraria" 2>/dev/null
            sed -i "\|$SERVER_SCRIPT_DIR|d" "$rc"
            ok "PATH limpiado: $(basename "$rc")"
        fi
    done
    fish="$HOME/.config/fish/config.fish"
    if [ -f "$fish" ] && grep -qF "$SERVER_SCRIPT_DIR" "$fish" 2>/dev/null; then
        cp "$fish" "$fish.bak-terraria" 2>/dev/null
        sed -i "\|$SERVER_SCRIPT_DIR|d" "$fish"
        ok "PATH limpiado: config.fish"
    fi

    if [ "$purge" = "1" ]; then
        rm -rf "$WORLDS_DIR" "$HOME/.config/playit_gg"
        rm -f "$CONFIG_FILE" "$CONFIG_FILE.bak" "$LOG_FILE" "$SERVER_LOG"
        ok "Mundos, configs y logs eliminados"
    fi

    echo ""
    ok "Desinstalación completada."
    info "Los paquetes 'mono', 'tmux', 'playit' y 'tur-repo' siguen instalados."
    info "Para liberar espacio: pkg uninstall mono tmux playit tur-repo"
}

# ═══════════════════════════════════════════════════
#   PASO 1 · ENTORNO
# ═══════════════════════════════════════════════════

verificar_entorno() {
    seccion "Verificando entorno"

    if [ -z "${TERMUX_VERSION:-}" ] && [ ! -d "/data/data/com.termux" ]; then
        err "Este script solo funciona en Termux."
        hint "Instala Termux desde F-Droid y vuelve a ejecutarlo."
        exit 1
    fi
    ok "Termux detectado"

    local disponible
    disponible=$(espacio_libre_mb "$HOME")
    if [ -z "${disponible:-}" ]; then
        warn "No se pudo calcular el espacio libre. Continuando."
    elif [ "$disponible" -lt "$MIN_SPACE_MB" ]; then
        err "Espacio insuficiente: ${disponible} MB (mínimo ${MIN_SPACE_MB} MB)."
        hint "Libera espacio y vuelve a ejecutarlo (prueba: pkg uninstall <paquete>)."
        exit 1
    else
        ok "Espacio libre: ${disponible} MB"
    fi

    if ! hay_red github.com && ! hay_red terraria.org; then
        err "Sin conexión a internet."
        hint "Comprueba Wi-Fi/datos y vuelve a ejecutar el script."
        exit 1
    fi
    ok "Conexión a internet"

    local old old_ver
    for old in "$HOME"/1[0-9][0-9][0-9]/; do
        [ -d "$old" ] || continue
        old_ver=$(basename "${old%/}")
        [ "$old_ver" = "$TERRARIA_VERSION" ] && continue
        [ -f "$old/Linux/TerrariaServer.exe" ] || continue
        warn "Versión antigua instalada: $old_ver"
        if preguntar_si_no "¿Eliminar ~/$old_ver?" 45; then
            rm -rf "${old%/}" && ok "Eliminada $old_ver"
        fi
    done
}

# ═══════════════════════════════════════════════════
#   PASO 2 · DEPENDENCIAS
# ═══════════════════════════════════════════════════

instalar_dependencias() {
    seccion "Dependencias base"

    # Solo se toca el mirror si el actual no funciona (y siempre con copia).
    if ! actualizar_indices; then
        warn "El mirror actual no responde. Cambiando a ${MIRROR_URL}"
        aplicar_mirror
        if ! actualizar_indices; then
            err "Sigue fallando la actualización de índices."
            hint "Revisa la conexión y $PREFIX/etc/apt/sources.list (copia en .bak)."
            exit 1
        fi
    fi

    local paquetes=(git wget unzip curl procps termux-api)
    [ "${SKIP_TMUX:-0}" = "1" ] || paquetes+=(tmux)

    local p instalados=() faltan=()
    for p in "${paquetes[@]}"; do
        if paquete_instalado "$p"; then instalados+=("$p"); else faltan+=("$p"); fi
    done
    [ ${#instalados[@]} -gt 0 ] && ok "Ya instalados: ${instalados[*]}"

    for p in "${faltan[@]}"; do
        if instalar_paquete "$p"; then
            ok "Instalado: $p"
        elif [ "$p" = "termux-api" ]; then
            warn "termux-api no disponible (opcional, se omite)."
        else
            err "No se pudo instalar $p."
            hint "Instálalo a mano ('pkg install $p') y vuelve a ejecutar el script."
            exit 1
        fi
    done
}

# ═══════════════════════════════════════════════════
#   PASO 3 · SERVIDOR
# ═══════════════════════════════════════════════════

instalar_terraria() {
    seccion "Servidor de Terraria ${TERRARIA_FULL}"

    if [ -f "$SERVER_EXE" ]; then
        ok "Ya instalado en ~/$TERRARIA_VERSION"
        SERVER_OK=1
        return 0
    fi

    if ! command -v mono >/dev/null 2>&1; then
        paso "Instalando Mono (puede tardar varios minutos)..."
        info "El progreso aparece abajo. No cierres la app."
        echo ""
        if ! instalar_paquete mono; then
            err "Falló la instalación de Mono."
            hint "Prueba 'pkg install mono' a mano y vuelve a ejecutar el script."
            exit 1
        fi
        if ! command -v mono >/dev/null 2>&1; then
            err "Mono no quedó disponible en PATH."
            hint "Abre una sesión nueva de Termux y vuelve a ejecutar el script."
            exit 1
        fi
        echo ""
    fi

    local url="https://terraria.org/api/download/pc-dedicated-server/terraria-server-${TERRARIA_VERSION}.zip"
    log "URL: $url"

    # -P (no -O): wget nombra el archivo como el basename de la URL, que es
    # justo $ZIP_FILE, y así -c puede reanudar de verdad un corte de red.
    paso "Descargando el servidor (si se corta, la próxima vez continúa)..."
    if ! wget -c --timeout=30 --tries=3 --show-progress \
              --user-agent="Mozilla/5.0" -P "$HOME" "$url"; then
        err "Falló la descarga de Terraria ${TERRARIA_FULL}."
        hint "Comprueba la URL en el navegador: $url"
        hint "Después vuelve a ejecutar el script: reanudará la descarga."
        exit 1
    fi
    log "Descarga OK: $url"

    if [ ! -f "$ZIP_FILE" ]; then
        err "wget terminó pero no se encuentra $ZIP_FILE."
        hint "Descárgalo a mano desde la URL y guárdalo como $ZIP_FILE."
        hint "Después vuelve a ejecutar el script: lo detectará y seguirá."
        exit 1
    fi

    local size=0
    size=$(wc -c < "$ZIP_FILE" 2>/dev/null | tr -d ' ')
    [[ "${size:-0}" =~ ^[0-9]+$ ]] || size=0
    if [ "$size" -lt 1000000 ]; then
        err "Archivo demasiado pequeño ($size bytes). ¿Versión inexistente?"
        hint "Borra $ZIP_FILE y vuelve a intentarlo (revisa el número de versión)."
        exit 1
    fi

    if ! unzip -tq "$ZIP_FILE" >/dev/null 2>&1; then
        err "ZIP corrupto o incompleto."
        hint "Borra $ZIP_FILE y vuelve a ejecutar el script para descargarlo limpio."
        exit 1
    fi

    paso "Extrayendo (solo la carpeta Linux)..."
    if ! unzip -q "$ZIP_FILE" "$TERRARIA_VERSION/Linux/*" -d "$HOME" >>"$LOG_FILE" 2>&1; then
        info "Extracción selectiva falló; probando extracción completa."
        if ! unzip -q "$ZIP_FILE" -d "$HOME" >>"$LOG_FILE" 2>&1; then
            err "No se pudo extraer el ZIP."
            hint "Borra $ZIP_FILE y vuelve a ejecutar el script."
            exit 1
        fi
    fi

    # Por si el zip no trae carpeta superior: reubicar el árbol Linux/
    if [ ! -f "$SERVER_EXE" ] && [ -f "$HOME/Linux/TerrariaServer.exe" ]; then
        mkdir -p "$SERVER_DIR" && mv "$HOME/Linux" "$SERVER_DIR/Linux"
    fi

    if [ ! -f "$SERVER_EXE" ]; then
        err "No se encontró $SERVER_EXE tras la extracción."
        hint "Revisa $LOG_FILE y vuelve a ejecutar el script."
        exit 1
    fi

    rm -f "$ZIP_FILE"

    # Usamos el Mono de Termux: sobra el runtime embebido.
    # (Sin -r: MonoBleedingEdge/ queda como red de seguridad.)
    rm -f "$SERVER_DIR/Linux/System"* "$SERVER_DIR/Linux/Mono"* \
          "$SERVER_DIR/Linux/monoconfig" "$SERVER_DIR/Linux/mscorlib.dll" 2>/dev/null

    ok "Instalado ($(human_size "$size")) en ~/$TERRARIA_VERSION"
    SERVER_OK=1
}

# ═══════════════════════════════════════════════════
#   PASO 4 · PLAYIT
# ═══════════════════════════════════════════════════

detectar_playit() {
    if command -v playitd >/dev/null 2>&1; then
        echo "daemon"
    elif command -v playit-cli >/dev/null 2>&1 || command -v playit >/dev/null 2>&1; then
        echo "legacy"
    else
        echo "none"
    fi
}

instalar_playit() {
    seccion "playit.gg"

    local tipo
    tipo=$(detectar_playit)
    if [ "$tipo" != "none" ]; then
        ok "Ya instalado ($tipo)"
        PLAYIT_OK=1
        return 0
    fi

    if instalar_paquete playit; then
        ok "Instalado"
        PLAYIT_OK=1
    else
        warn "No se pudo instalar playit.gg."
        hint "Descárgalo desde https://playit.gg/download o reejecuta más tarde."
    fi
}

configurar_playit() {
    if [ ! -t 0 ]; then
        warn "Sin terminal interactiva. Configura playit con: playit-cli status"
        return 0
    fi

    echo ""
    echo -e "${BOLD}${CYAN}Configurando playit.gg${NC}"
    echo ""

    local tipo
    tipo=$(detectar_playit)

    case "$tipo" in
        daemon) configurar_playit_daemon ;;
        legacy) configurar_playit_legacy ;;
        *)      err "playit no está instalado."; return 1 ;;
    esac
}

configurar_playit_daemon() {
    if ! pgrep -x playitd >/dev/null 2>&1; then
        paso "Arrancando playitd..."
        playitd >/dev/null 2>&1 &
        local i=0
        while [ "$i" -lt 10 ]; do
            pgrep -x playitd >/dev/null 2>&1 && break
            sleep 1
            i=$((i + 1))
        done
    fi

    local status
    status=$(playit-cli status 2>/dev/null || true)

    if ! echo "$status" | grep -q "running"; then
        err "playitd no está corriendo. Prueba manualmente: playitd"
        return 1
    fi

    local puerto
    puerto=$(leer_puerto)

    if echo "$status" | grep -q "Secret configured: true"; then
        ok "Agente ya autenticado en tu cuenta de playit.gg"
        echo ""
        echo -e "  ${BOLD}Crear el túnel:${NC}"
        echo ""
        echo -e "  ${DIM}1.${NC} Abre ${CYAN}https://playit.gg/account/tunnels${NC}"
        echo -e "  ${DIM}2.${NC} Click en ${BOLD}Add Tunnel${NC}"
        echo -e "  ${DIM}3.${NC} En ${BOLD}Tunnel Type${NC}, selecciona ${BOLD}Terraria${NC}"
        echo -e "  ${DIM}4.${NC} Local address: ${BOLD}127.0.0.1:${puerto}${NC}"
        echo -e "  ${DIM}5.${NC} Copia la dirección pública que te asigne"
        echo ""
    else
        info "Falta vincular el agente a tu cuenta"
        echo ""
        echo -e "  ${DIM}1.${NC} Ejecuta: ${CYAN}playit-cli claim generate${NC}"
        echo -e "  ${DIM}2.${NC} Anota el código"
        echo -e "  ${DIM}3.${NC} Ve a ${CYAN}https://playit.gg/claim${NC} y mete el código"
        echo -e "  ${DIM}4.${NC} Vuelve y ejecuta: ${CYAN}playit-cli claim exchange <código>${NC}"
        echo ""
    fi
}

configurar_playit_legacy() {
    local puerto
    puerto=$(leer_puerto)
    echo -e "  ${DIM}1.${NC} Se abrirá playit y mostrará un enlace"
    echo -e "  ${DIM}2.${NC} Ábrelo en el navegador e inicia sesión"
    echo -e "  ${DIM}3.${NC} Crea un túnel de tipo ${BOLD}Terraria${NC} → ${BOLD}127.0.0.1:${puerto}${NC}"
    echo -e "  ${DIM}4.${NC} Sal con ${BOLD}exit${NC} o con ${BOLD}Ctrl+C${NC}"
    echo ""
    # Sin timeout: si venciese, playit te secuestraba la terminal.
    read -r -p "  ENTER para continuar..." || true

    # Ctrl+C debe cortar playit, no el instalador: neutralizamos el trap.
    trap ':' INT
    if command -v playit-cli >/dev/null 2>&1; then
        playit-cli
    elif command -v playit >/dev/null 2>&1; then
        playit
    fi
    trap 'on_signal 130' INT
}

# ═══════════════════════════════════════════════════
#   PASO 5 · SCRIPTS DE INICIO
# ═══════════════════════════════════════════════════

crear_tconfig() {
    emitir "$SERVER_SCRIPT_DIR/tconfig" << 'EOF'
#!/data/data/com.termux/files/usr/bin/bash
# tconfig — editor interactivo de la configuración del servidor de Terraria
# (servidor @@FULL_VERSION@@).
#
#   1-4  jugadores máximos, puerto, contraseña, MOTD
#   5    mundo: elegir existente, crear nuevo, ruta manual o quitar
#   g    guardar y salir          q   salir sin guardar
#
# Se guarda en @@CONFIG_FILE@@ y 'tserver' lo carga automáticamente.
# Si el mundo queda sin asignar, el servidor preguntará cuál usar al arrancar.
#
# Normalmente no hace falta invocarlo directamente: 'tmanage' → Configuración
# te lleva aquí.

CONFIG="@@CONFIG_FILE@@"
WORLDS_DIR="@@WORLDS_DIR@@"
SERVER="@@SERVER_EXE@@"
MONO_ARGS=(--server --gc=sgen -O=all)

mkdir -p "$WORLDS_DIR"

# Lee una clave del config (tolera CRLF).
cfg() { grep -E "^$1=" "$CONFIG" 2>/dev/null | cut -d= -f2- | tr -d '\r'; }

leer() {
    world=$(cfg world)
    maxplayers=$(cfg maxplayers)
    port=$(cfg port)
    password=$(cfg password)
    motd=$(cfg motd)
    [ -n "$maxplayers" ] || maxplayers=16
    [ -n "$port" ] || port=7777
    [ -n "$motd" ] || motd="Servidor de Terraria"
}

guardar() {
    [ -f "$CONFIG" ] && cp "$CONFIG" "$CONFIG.bak"
    {
        echo "# Configuración del servidor de Terraria"
        echo "# Editar con: tconfig (o desde tmanage)"
        echo ""
        [ -n "$world" ] && printf 'world=%s\n' "$world"
        printf 'maxplayers=%s\n' "$maxplayers"
        printf 'port=%s\n' "$port"
        [ -n "$password" ] && printf 'password=%s\n' "$password"
        printf 'motd=%s\n' "$motd"
    } > "$CONFIG"
}

mostrar() {
    limpiar
    echo ""
    echo "  ── Configuración del servidor ──"
    echo ""
    if [ -n "$nota" ]; then
        printf "  [!] %s\n\n" "$nota"
    fi
    printf "  1) Jugadores máximos : %s\n" "$maxplayers"
    printf "  2) Puerto            : %s\n" "$port"
    if [ -n "$password" ]; then
        printf "  3) Contraseña        : %s\n" "(oculta)"
    else
        printf "  3) Contraseña        : %s\n" "(ninguna)"
    fi
    printf "  4) MOTD              : %s\n" "$motd"
    if [ -n "$world" ]; then
        printf "  5) Mundo             : %s\n" "$(basename "$world" .wld)"
    else
        printf "  5) Mundo             : %s\n" "(sin asignar: el servidor preguntará)"
    fi
    echo ""
    echo "  g) Guardar y salir"
    echo "  q) Salir sin guardar"
    echo ""
}

# Genera un mundo con un config temporal y corta el servidor cuando
# ya está escuchando (el .wld queda guardado en disco).
generar_mundo() {
    local nombre="$1" ruta="$2" tam="$3" dif="$4"
    local tmpconf log_tmp pid elapsed=0 max_wait=240

    tmpconf=$(mktemp) || return 1
    log_tmp=$(mktemp) || { rm -f "$tmpconf"; return 1; }

    {
        printf 'world=%s\n' "$ruta"
        printf 'worldname=%s\n' "$nombre"
        printf 'autocreate=%s\n' "$tam"
        printf 'difficulty=%s\n' "$dif"
    } > "$tmpconf"

    echo ""
    echo "  Generando mundo (1-3 min). Espera por favor..."
    echo ""

    mono "${MONO_ARGS[@]}" "$SERVER" -config "$tmpconf" \
        -autocreate "$tam" -world "$ruta" -worldname "$nombre" \
        > "$log_tmp" 2>&1 &
    pid=$!

    while [ "$elapsed" -lt "$max_wait" ]; do
        kill -0 "$pid" 2>/dev/null || break
        if grep -q "Listening on port" "$log_tmp" 2>/dev/null; then
            sleep 3
            break
        fi
        sleep 1
        elapsed=$((elapsed + 1))
        [ $((elapsed % 5)) -eq 0 ] && printf '\r  Generando... %ds ' "$elapsed"
    done
    printf '\r%40s\r' ""

    kill -TERM "$pid" 2>/dev/null
    wait "$pid" 2>/dev/null
    rm -f "$tmpconf"

    if [ -f "$ruta" ] && [ -s "$ruta" ]; then
        echo "  ✓ Mundo creado: $nombre"
        rm -f "$log_tmp"
        return 0
    fi

    echo "  ✗ Falló la creación del mundo"
    echo ""
    echo "  Últimas líneas del log:"
    tail -n 5 "$log_tmp" 2>/dev/null | sed 's/^/    /'
    rm -f "$log_tmp"
    return 1
}

editar_mundo() {
    local mundos=() f i=1 opt ruta nombre tam dif conf

    for f in "$WORLDS_DIR"/*.wld; do
        [ -f "$f" ] || continue
        mundos+=("$f")
    done

    limpiar
    echo ""
    echo "  ── Selección de mundo ──"
    echo ""

    if [ ${#mundos[@]} -gt 0 ]; then
        echo "  Mundos existentes:"
        for f in "${mundos[@]}"; do
            echo "    $i) $(basename "$f" .wld)"
            i=$((i + 1))
        done
        echo ""
    else
        echo "  (no hay mundos todavía)"
        echo ""
    fi

    echo "  n) Crear mundo nuevo"
    echo "  m) Introducir ruta manualmente"
    [ -n "$world" ] && echo "  x) Quitar mundo actual"
    echo "  c) Cancelar"
    echo ""
    read -r -p "  Opción: " opt || return 0

    case "$opt" in
        c|C) return 0 ;;
        x|X)
            world=""
            return 0
            ;;
        m|M)
            read -r -p "  Ruta completa del .wld: " ruta || return 0
            if [ -f "$ruta" ]; then
                world="$ruta"
            else
                nota="Esa ruta no existe: $ruta"
            fi
            return 0
            ;;
        n|N)
            read -r -p "  Nombre del mundo: " nombre || return 0
            if [ -z "$nombre" ]; then
                nota="Nombre vacío: no se creó ningún mundo."
                return 0
            fi

            if [[ "$nombre" == */* ]]; then
                nota="El nombre no puede contener barras."
                return 0
            fi

            if [[ "$nombre" =~ [[:space:]] ]]; then
                echo ""
                echo "  [!] El nombre tiene espacios."
                echo "      Pueden dar problemas con algunas herramientas."
                read -r -p "  ¿Continuar? (s/n): " conf || return 0
                case "$conf" in
                    s|S|si|Si|SI|sí|Sí|SÍ|y|Y) ;;
                    *) return 0 ;;
                esac
            fi

            ruta="$WORLDS_DIR/${nombre}.wld"

            # Nunca se borra un mundo sin más: se aparta a .bak
            if [ -e "$ruta" ]; then
                echo ""
                echo "  [!] Ya existe $nombre.wld"
                read -r -p "  ¿Sobrescribir? La copia actual se guardará como .bak (s/n): " conf || return 0
                case "$conf" in
                    s|S|si|Si|SI|sí|Sí|SÍ|y|Y) mv -f "$ruta" "$ruta.bak" ;;
                    *) return 0 ;;
                esac
            fi

            echo ""
            echo "  Tamaño:"
            echo "    1) Pequeño"
            echo "    2) Mediano"
            echo "    3) Grande"
            read -r -p "  Opción (1/2/3): " tam || return 0
            case "$tam" in 1|2|3) ;; *) tam=2 ;; esac

            echo ""
            echo "  Dificultad:"
            echo "    1) Clásico"
            echo "    2) Experto"
            echo "    3) Maestro"
            echo "    4) Viaje"
            read -r -p "  Opción (1-4): " dif || return 0
            case "$dif" in 1|2|3|4) ;; *) dif=1 ;; esac
            dif=$((dif - 1))    # Terraria: 0 clásico, 1 experto, 2 maestro, 3 viaje

            if generar_mundo "$nombre" "$ruta" "$tam" "$dif"; then
                world="$ruta"
            else
                nota="La creación del mundo falló (ver salida arriba)."
            fi
            return 0
            ;;
        *)
            if [[ "$opt" =~ ^[0-9]+$ ]] && [ "$opt" -ge 1 ] && [ "$opt" -le ${#mundos[@]} ]; then
                world="${mundos[$((opt - 1))]}"
            else
                nota="Opción no válida."
            fi
            return 0
            ;;
    esac
}

limpiar() { [ -n "${TERM:-}" ] && clear 2>/dev/null; return 0; }

nota=""
cambios=0
leer
while true; do
    mostrar
    read -r -p "  Opción: " opt || {
        # Ctrl+D con cambios: avisar antes de salir.
        if [ "$cambios" = "1" ]; then
            echo ""
            echo -n "  Hay cambios sin guardar. ¿Salir? (s/n): "
            read -r conf || exit 0
            case "$conf" in
                s|S|si|Si|SI|sí|Sí|SÍ|y|Y) exit 0 ;;
                *) nota="Salida cancelada."; continue ;;
            esac
        fi
        exit 0
    }
    nota=""

    case "$opt" in
        1)
            read -r -p "  Jugadores (1-255): " v || break
            if [[ "$v" =~ ^[0-9]+$ ]] && [ "$v" -ge 1 ] && [ "$v" -le 255 ]; then
                maxplayers="$v"; cambios=1
            else
                nota="Jugadores: valor no válido (usa un número entre 1 y 255)."
            fi
            ;;
        2)
            read -r -p "  Puerto (1-65535): " v || break
            if [[ "$v" =~ ^[0-9]+$ ]] && [ "$v" -ge 1 ] && [ "$v" -le 65535 ]; then
                port="$v"; cambios=1
            else
                nota="Puerto: valor no válido (usa un número entre 1 y 65535)."
            fi
            ;;
        3)
            read -r -s -p "  Contraseña (vacío = ninguna): " v || break
            echo ""
            password="$v"; cambios=1
            ;;
        4)
            read -r -p "  MOTD: " v || break
            if [ -n "$v" ]; then
                motd="$v"; cambios=1
            else
                nota="MOTD vacío: no se cambió."
            fi
            ;;
        5)
            editar_mundo
            cambios=1
            ;;
        g|G)
            guardar
            echo ""
            echo "  ✓ Configuración guardada en $CONFIG"
            if [ -z "$world" ]; then
                echo "    El servidor preguntará el mundo al arrancar."
            fi
            echo ""
            exit 0
            ;;
        q|Q)
            if [ "$cambios" = "1" ]; then
                echo ""
                echo -n "  Hay cambios sin guardar. ¿Salir de todas formas? (s/n): "
                read -r conf || exit 0
                case "$conf" in
                    s|S|si|Si|SI|sí|Sí|SÍ|y|Y) exit 0 ;;
                    *) nota="Salida cancelada." ;;
                esac
            else
                exit 0
            fi
            ;;
        *)
            nota="Opción no válida: $opt"
            ;;
    esac
done
EOF
    chmod +x "$SERVER_SCRIPT_DIR/tconfig"
}

crear_tserver() {
    emitir "$SERVER_SCRIPT_DIR/tserver" << 'EOF'
#!/data/data/com.termux/files/usr/bin/bash
# tserver — arranca el servidor de Terraria con @@CONFIG_FILE@@.
# Uso habitual: 'tmanage' para el menú, o ~/iniciar_terraria*.sh para el
# arranque completo (con playit y wake-lock). Este comando es para cuando
# quieres solo el servidor, sin playit.
CONFIG="@@CONFIG_FILE@@"
SERVER="@@SERVER_EXE@@"
MONO_ARGS=(--server --gc=sgen -O=all)

if [ ! -f "$SERVER" ]; then
    echo "No se encuentra el servidor: $SERVER"
    exit 1
fi
if [ ! -f "$CONFIG" ]; then
    echo "No hay configuración. Ejecuta 'tconfig' para crearla."
    exit 1
fi

exec mono "${MONO_ARGS[@]}" "$SERVER" -config "$CONFIG" "$@"
EOF
    chmod +x "$SERVER_SCRIPT_DIR/tserver"
}

crear_runner() {
    emitir "$RUNNER" << 'EOF'
#!/data/data/com.termux/files/usr/bin/bash
# Runner: wake lock + playit + servidor. Lo usan iniciar_terraria*.sh
TSERVER_BIN="@@SCRIPT_DIR@@/tserver"

if command -v termux-wake-lock >/dev/null 2>&1; then
    if termux-wake-lock 2>/dev/null; then
        echo "[OK] Wake lock activado"
    else
        echo "[!] Wake lock falló. El servidor se detendrá al apagar la pantalla."
    fi
else
    echo "[!] termux-wake-lock no disponible."
fi

_runner_cleaning=0
cleanup_runner() {
    [ "$_runner_cleaning" = "1" ] && return 0
    _runner_cleaning=1
    if [ -n "${PLAYITD_PID:-}" ] && kill -0 "$PLAYITD_PID" 2>/dev/null; then
        echo "Deteniendo playitd..."
        kill "$PLAYITD_PID" 2>/dev/null
        wait "$PLAYITD_PID" 2>/dev/null
    fi
    if [ -n "${PLAYIT_PID:-}" ] && kill -0 "$PLAYIT_PID" 2>/dev/null; then
        kill "$PLAYIT_PID" 2>/dev/null
        wait "$PLAYIT_PID" 2>/dev/null
    fi
    command -v termux-wake-unlock >/dev/null 2>&1 && termux-wake-unlock 2>/dev/null
    return 0
}
trap cleanup_runner EXIT
trap 'cleanup_runner; exit 130' INT
trap 'cleanup_runner; exit 143' TERM

if command -v playitd >/dev/null 2>&1; then
    if pgrep -x playitd >/dev/null 2>&1; then
        echo "[OK] playitd ya estaba corriendo"
    else
        playitd >/dev/null 2>&1 &
        PLAYITD_PID=$!
        i=0
        while [ "$i" -lt 10 ]; do
            pgrep -x playitd >/dev/null 2>&1 && break
            sleep 1
            i=$((i + 1))
        done
        if pgrep -x playitd >/dev/null 2>&1; then
            echo "[OK] playitd iniciado"
        else
            echo "[!] playitd no arrancó. Túnel no disponible."
            PLAYITD_PID=""
        fi
    fi
elif command -v playit-cli >/dev/null 2>&1; then
    playit-cli --log-level error >/dev/null 2>&1 &
    PLAYIT_PID=$!
    sleep 3
    echo "[OK] playit-cli iniciado"
elif command -v playit >/dev/null 2>&1; then
    playit --log-level error >/dev/null 2>&1 &
    PLAYIT_PID=$!
    sleep 3
    echo "[OK] playit iniciado"
fi

"$TSERVER_BIN"
EOF
    chmod +x "$RUNNER"
}

crear_lanzadores() {
    emitir "$HOME/iniciar_terraria.sh" << 'EOF'
#!/data/data/com.termux/files/usr/bin/bash
# Arranca el servidor en primer plano (con playit + wake-lock).
# Para el uso diario normalmente bastará con: tmanage
exec "@@RUNNER@@"
EOF
    chmod +x "$HOME/iniciar_terraria.sh"

    [ "${SKIP_TMUX:-0}" = "1" ] && return 0
    command -v tmux >/dev/null 2>&1 || return 0

    emitir "$HOME/iniciar_terraria_tmux.sh" << 'EOF'
#!/data/data/com.termux/files/usr/bin/bash
# Arranca el servidor en una sesión tmux (sobrevive al cierre de la app).
# Normalmente invocado desde tmanage, no a mano.
SESSION="terraria"
RUNNER="@@RUNNER@@"
SERVER_LOG="@@SERVER_LOG@@"

if ! command -v tmux >/dev/null 2>&1; then
    echo "tmux no está instalado."
    exit 1
fi

if tmux has-session -t "$SESSION" 2>/dev/null; then
    echo "Ya hay una sesión '$SESSION' abierta."
    echo "Ver:     tmux attach -t $SESSION"
    echo "Detener: tmux kill-session -t $SESSION"
    exit 0
fi

# Instancias sueltas de playit de ejecuciones anteriores pueden interferir.
if command -v pkill >/dev/null 2>&1; then
    pkill -x playitd  2>/dev/null
    pkill -x playit   2>/dev/null
    pkill -x playit-cli 2>/dev/null
    sleep 1
fi

if ! tmux new-session -d -s "$SESSION" "$RUNNER"; then
    echo "Fallo al crear la sesión tmux."
    exit 1
fi

# Copia la consola del servidor en un log: si la sesión muere, se ve por qué.
tmux pipe-pane -o -t "$SESSION" "cat >> '$SERVER_LOG'"

sleep 2
if ! tmux has-session -t "$SESSION" 2>/dev/null; then
    echo "La sesión tmux murió al iniciar. Últimas líneas de $SERVER_LOG:"
    tail -n 10 "$SERVER_LOG" 2>/dev/null | sed 's/^/  /'
    exit 1
fi

echo "Servidor iniciado."
EOF
    chmod +x "$HOME/iniciar_terraria_tmux.sh"
}

crear_tmanage() {
    emitir "$SERVER_SCRIPT_DIR/tmanage" << 'EOF'
#!/data/data/com.termux/files/usr/bin/bash
# ═══════════════════════════════════════════════════
#   tmanage — gestión del servidor de Terraria
# ═══════════════════════════════════════════════════
# Este es el comando que usarás a diario. Menú interactivo con
# selectores numéricos: arrancar, parar, guardar, mundos, jugadores,
# configuración. Todo desde aquí.
#
# Uso:  tmanage              → menú interactivo
#       tmanage status       → estado del servidor y playit
#       tmanage --help       → ayuda

set -uo pipefail

CONFIG_FILE="@@CONFIG_FILE@@"
WORLDS_DIR="@@WORLDS_DIR@@"
SERVER_SCRIPT_DIR="@@SCRIPT_DIR@@"
RUNNER="@@RUNNER@@"
SERVER_LOG="@@SERVER_LOG@@"
SESSION="terraria"

if [ -t 1 ]; then
    GREEN='\033[0;32m'; LGREEN='\033[1;32m'
    YELLOW='\033[1;33m'; RED='\033[0;31m'
    CYAN='\033[0;36m'; BOLD='\033[1m'; DIM='\033[2m'; NC='\033[0m'
else
    GREEN=''; LGREEN=''; YELLOW=''; RED=''
    CYAN=''; BOLD=''; DIM=''; NC=''
fi

ok()   { echo -e "  ${GREEN}✓${NC} $1"; return 0; }
info() { echo -e "  ${CYAN}·${NC} $1"; return 0; }
warn() { echo -e "  ${YELLOW}!${NC} $1"; return 0; }
err()  { echo -e "  ${RED}✗${NC} $1"; return 0; }
hint() { echo -e "  ${DIM}→ $1${NC}"; return 0; }

limpiar() { [ -n "${TERM:-}" ] && clear 2>/dev/null; return 0; }
servidor_corriendo() { tmux has-session -t "$SESSION" 2>/dev/null; }
playit_corriendo() {
    pgrep -x playitd >/dev/null 2>&1 || pgrep -x playit >/dev/null 2>&1
}

# ── Comprobaciones previas ─────────────────────────
requiere_instalacion() {
    local falta=0
    [ -x "$SERVER_SCRIPT_DIR/tserver" ] || { err "No se encuentra tserver instalado."; falta=1; }
    [ -f "$CONFIG_FILE" ]              || { err "No hay configuración del servidor."; falta=1; }
    if [ "$falta" = "1" ]; then
        hint "Ejecuta el instalador primero."
        exit 1
    fi
    if ! command -v tmux >/dev/null 2>&1; then
        err "tmux no está instalado."
        hint "Instálalo con: pkg install tmux"
        exit 1
    fi
}

# ── Envío de comandos al servidor ──────────────────
enviar() {
    servidor_corriendo || { err "El servidor no está corriendo."; return 1; }
    tmux send-keys -t "$SESSION" "$1" Enter
    return 0
}

# ── Acciones ───────────────────────────────────────
acc_status() {
    echo ""
    if servidor_corriendo; then
        ok "Servidor: corriendo"
        local puerto mundo
        puerto=$(grep -E '^port=' "$CONFIG_FILE" 2>/dev/null | cut -d= -f2- | tr -d '\r')
        mundo=$(grep -E '^world=' "$CONFIG_FILE" 2>/dev/null | cut -d= -f2- | tr -d '\r')
        [ -n "$puerto" ] && info "Puerto: $puerto"
        if [ -n "$mundo" ]; then
            info "Mundo:  $(basename "$mundo" .wld)"
        else
            info "Mundo:  (sin asignar; se pregunta al arrancar)"
        fi
    else
        warn "Servidor: detenido"
    fi

    if playit_corriendo; then
        ok "playit:  activo"
    else
        warn "playit:  inactivo"
    fi
    echo ""
}

acc_start() {
    if servidor_corriendo; then
        warn "El servidor ya está corriendo."
        return 0
    fi
    if [ -x "$HOME/iniciar_terraria_tmux.sh" ]; then
        "$HOME/iniciar_terraria_tmux.sh"
    else
        err "No se encuentra ~/iniciar_terraria_tmux.sh."
        hint "Ejecuta '~/iniciar_terraria.sh' o revisa la instalación."
    fi
}

acc_attach() {
    servidor_corriendo || { err "El servidor no está corriendo."; return 1; }
    info "Entrando a la consola (Ctrl+B, luego D para salir)..."
    sleep 1
    tmux attach -d -t "$SESSION"
}

acc_save() {
    enviar "save" || return 1
    ok "Guardado solicitado."
}

acc_players() {
    enviar "playing" || return 1
    sleep 1
    echo ""
    info "Respuesta del servidor:"
    echo ""
    tmux capture-pane -p -t "$SESSION" 2>/dev/null | tail -n 12 | sed 's/^/    /'
    echo ""
}

acc_stop() {
    servidor_corriendo || { warn "El servidor no está corriendo."; return 0; }
    echo -n "  ¿Guardar y apagar el servidor? (s/n): "
    read -r r || r="n"
    case "$r" in
        s|S|si|Si|SI|sí|Sí|SÍ|y|Y) ;;
        *) info "Cancelado."; return 0 ;;
    esac
    enviar "exit" || return 1
    ok "Apagando (guardando)..."
    local i=0
    while [ "$i" -lt 30 ] && servidor_corriendo; do sleep 1; i=$((i + 1)); done
    if servidor_corriendo; then
        warn "No terminó por sí solo en 30s. Forzando cierre."
        tmux kill-session -t "$SESSION" 2>/dev/null
    fi
    ok "Servidor detenido."
}

acc_stop_nosave() {
    servidor_corriendo || { warn "El servidor no está corriendo."; return 0; }
    echo -n "  ¿Apagar SIN guardar? Se perderá el progreso desde el último save (s/n): "
    read -r r || r="n"
    case "$r" in
        s|S|si|Si|SI|sí|Sí|SÍ|y|Y) ;;
        *) info "Cancelado."; return 0 ;;
    esac
    enviar "exit-nosave" || return 1
    ok "Apagando sin guardar..."
    local i=0
    while [ "$i" -lt 30 ] && servidor_corriendo; do sleep 1; i=$((i + 1)); done
    if servidor_corriendo; then
        tmux kill-session -t "$SESSION" 2>/dev/null
    fi
    ok "Servidor detenido."
}

acc_restart() {
    if ! servidor_corriendo; then
        acc_start
        return 0
    fi
    echo -n "  ¿Guardar y reiniciar el servidor? (s/n): "
    read -r r || r="n"
    case "$r" in
        s|S|si|Si|SI|sí|Sí|SÍ|y|Y) ;;
        *) info "Cancelado."; return 0 ;;
    esac
    enviar "exit" || return 1
    local i=0
    while [ "$i" -lt 30 ] && servidor_corriendo; do sleep 1; i=$((i + 1)); done
    if servidor_corriendo; then
        tmux kill-session -t "$SESSION" 2>/dev/null
        sleep 1
    fi
    acc_start
}

acc_config() {
    if [ -x "$SERVER_SCRIPT_DIR/tconfig" ]; then
        "$SERVER_SCRIPT_DIR/tconfig"
    else
        err "No se encuentra tconfig."
    fi
}

# ── Mundos ─────────────────────────────────────────
mundo_actual() {
    [ -f "$CONFIG_FILE" ] && grep -E '^world=' "$CONFIG_FILE" | cut -d= -f2- | tr -d '\r'
}

actualizar_config_mundo() {
    local ruta="$1"
    [ -f "$CONFIG_FILE" ] || return 0
    if grep -qE '^world=' "$CONFIG_FILE"; then
        sed -i "s|^world=.*|world=$ruta|" "$CONFIG_FILE"
    else
        sed -i "1a world=$ruta" "$CONFIG_FILE"
    fi
}

validar_wld() {
    local f="$1"
    [ -f "$f" ] || return 1
    [ "$(wc -c < "$f" 2>/dev/null || echo 0)" -gt 1000 ] || return 1
    head -c 20 "$f" 2>/dev/null | grep -q "Relogic" && return 0
    return 1
}

menu_worlds() {
    while true; do
        limpiar
        echo ""
        echo -e "${BOLD}${CYAN}Mundos${NC}"
        echo -e "${DIM}$WORLDS_DIR${NC}"
        echo ""

        local mundos=() f i=1
        for f in "$WORLDS_DIR"/*.wld; do
            [ -f "$f" ] || continue
            mundos+=("$f")
        done

        local activo
        activo=$(mundo_actual)

        if [ ${#mundos[@]} -gt 0 ]; then
            for f in "${mundos[@]}"; do
                local marca=""
                [ "$f" = "$activo" ] && marca=" ${GREEN}(activo)${NC}"
                echo -e "    $i) $(basename "$f" .wld)  ${DIM}$(du -h "$f" | cut -f1)${NC}${marca}"
                i=$((i + 1))
            done
        else
            warn "No hay mundos todavía."
        fi

        echo ""
        echo "  1) Crear o asignar mundo (abre tconfig)"
        echo "  2) Renombrar un mundo"
        echo "  3) Borrar un mundo"
        echo "  4) Importar mundo desde URL"
        echo "  5) Volver"
        echo ""
        echo -n "  Opción: "
        read -r opt || return 0

        case "$opt" in
            1) acc_config ;;
            2) worlds_renombrar ;;
            3) worlds_borrar ;;
            4)
                echo ""
                echo -n "  URL directa del .wld: "
                read -r url || continue
                echo -n "  Nombre (sin .wld): "
                read -r nombre || continue
                worlds_importar "$url" "$nombre"
                echo -n "  ENTER para continuar..."
                read -r _ || true
                ;;
            5) return 0 ;;
            *) err "Opción no válida." ;;
        esac
    done
}

worlds_renombrar() {
    local mundos=() f i=1
    for f in "$WORLDS_DIR"/*.wld; do
        [ -f "$f" ] || continue
        mundos+=("$f")
    done
    [ ${#mundos[@]} -eq 0 ] && { warn "No hay mundos."; return 0; }

    echo ""
    for f in "${mundos[@]}"; do
        echo "    $i) $(basename "$f" .wld)"
        i=$((i + 1))
    done
    echo ""
    echo -n "  Número del mundo a renombrar (0 = cancelar): "
    read -r opt || return 0
    [[ "$opt" =~ ^[0-9]+$ ]] || { err "Entrada no válida."; return 0; }
    [ "$opt" -eq 0 ] && return 0
    [ "$opt" -ge 1 ] && [ "$opt" -le ${#mundos[@]} ] || { err "Fuera de rango."; return 0; }

    local viejo="${mundos[$((opt - 1))]}"
    local viejo_nombre
    viejo_nombre=$(basename "$viejo" .wld)

    echo -n "  Nuevo nombre (sin .wld): "
    read -r nuevo || return 0
    [ -n "$nuevo" ] || { err "Nombre vacío."; return 0; }
    [[ "$nuevo" == */* ]] && { err "El nombre no puede contener '/'."; return 0; }

    local nuevo_path="$WORLDS_DIR/${nuevo}.wld"
    [ -e "$nuevo_path" ] && { err "Ya existe '$nuevo'."; return 0; }

    if mv "$viejo" "$nuevo_path"; then
        [ -f "$WORLDS_DIR/${viejo_nombre}.twld" ] && \
            mv "$WORLDS_DIR/${viejo_nombre}.twld" "$WORLDS_DIR/${nuevo}.twld" 2>/dev/null
        local act
        act=$(mundo_actual)
        if [ "$act" = "$viejo" ]; then
            actualizar_config_mundo "$nuevo_path"
        fi
        ok "Renombrado: '$viejo_nombre' → '$nuevo'"
    else
        err "No se pudo renombrar."
    fi
    echo -n "  ENTER para continuar..."
    read -r _ || true
}

worlds_borrar() {
    local mundos=() f i=1
    for f in "$WORLDS_DIR"/*.wld; do
        [ -f "$f" ] || continue
        mundos+=("$f")
    done
    [ ${#mundos[@]} -eq 0 ] && { warn "No hay mundos."; return 0; }

    echo ""
    for f in "${mundos[@]}"; do
        echo "    $i) $(basename "$f" .wld)"
        i=$((i + 1))
    done
    echo ""
    echo -n "  Número del mundo a BORRAR (0 = cancelar): "
    read -r opt || return 0
    [[ "$opt" =~ ^[0-9]+$ ]] || { err "Entrada no válida."; return 0; }
    [ "$opt" -eq 0 ] && return 0
    [ "$opt" -ge 1 ] && [ "$opt" -le ${#mundos[@]} ] || { err "Fuera de rango."; return 0; }

    local victima="${mundos[$((opt - 1))]}"
    local victima_nombre
    victima_nombre=$(basename "$victima" .wld)

    echo -n "  ¿Borrar '$victima_nombre'? (escribe BORRAR): "
    read -r conf || return 0
    [ "$conf" = "BORRAR" ] || { info "Cancelado."; return 0; }

    local bak="$WORLDS_DIR/${victima_nombre}.wld.bak-$(date +%Y%m%d-%H%M%S)"
    cp "$victima" "$bak" 2>/dev/null

    if rm -f "$victima"; then
        rm -f "$WORLDS_DIR/${victima_nombre}.twld" 2>/dev/null
        ok "Borrado: $victima_nombre"
        info "Backup: $bak"
        local act
        act=$(mundo_actual)
        if [ "$act" = "$victima" ]; then
            sed -i "/^world=/d" "$CONFIG_FILE"
            warn "Era el mundo activo: se ha desasignado (el server preguntará)."
        fi
    else
        err "No se pudo borrar."
    fi
    echo -n "  ENTER para continuar..."
    read -r _ || true
}

worlds_importar() {
    local url="$1" nombre="$2"
    if [ -z "$url" ] || [ -z "$nombre" ]; then
        err "Uso: importar con URL y nombre."
        return 1
    fi
    [[ "$nombre" == */* ]] && { err "El nombre no puede contener '/'."; return 1; }

    local destino="$WORLDS_DIR/${nombre}.wld"
    [ -e "$destino" ] && { err "Ya existe $destino"; return 1; }

    mkdir -p "$WORLDS_DIR"
    info "Descargando..."
    if ! wget -q --show-progress "$url" -O "$destino"; then
        err "Fallo la descarga."
        rm -f "$destino"
        return 1
    fi

    if ! validar_wld "$destino"; then
        err "El archivo no parece un mundo de Terraria válido."
        rm -f "$destino"
        return 1
    fi

    ok "Mundo importado: $nombre ($(du -h "$destino" | cut -f1))"
    hint "Asignalo desde: tconfig → opción 5"
}

# ── Menú principal ─────────────────────────────────
menu_principal() {
    while true; do
        limpiar
        echo ""
        echo -e "${BOLD}${CYAN}TERRARIA — Gestión del servidor${NC}"
        echo -e "${DIM}Termux / Android${NC}"
        echo ""

        if servidor_corriendo; then
            echo -e "  ${GREEN}●${NC} Servidor: ${GREEN}corriendo${NC}"
        else
            echo -e "  ${DIM}○${NC} Servidor: detenido"
        fi
        if playit_corriendo; then
            echo -e "  ${GREEN}●${NC} playit:   ${GREEN}activo${NC}"
        else
            echo -e "  ${DIM}○${NC} playit:   inactivo"
        fi
        echo ""

        if servidor_corriendo; then
            echo "  1) Entrar a la consola"
            echo "  2) Ver jugadores conectados"
            echo "  3) Guardar el mundo"
            echo "  4) Reiniciar (guardando)"
            echo "  5) Apagar (guardando)"
            echo "  6) Apagar sin guardar"
            echo ""
            echo "  7) Mundos"
            echo "  8) Configuración"
            echo "  9) Estado detallado"
            echo "  0) Salir"
        else
            echo "  1) Arrancar servidor"
            echo "  2) Mundos"
            echo "  3) Configuración"
            echo "  4) Estado detallado"
            echo "  0) Salir"
        fi
        echo ""
        echo -n "  Opción: "
        read -r opt || return 0

        if servidor_corriendo; then
            case "$opt" in
                1) acc_attach ;;
                2) acc_players; echo -n "  ENTER para continuar..."; read -r _ || true ;;
                3) acc_save ;;
                4) acc_restart ;;
                5) acc_stop ;;
                6) acc_stop_nosave ;;
                7) menu_worlds ;;
                8) acc_config ;;
                9) acc_status; echo -n "  ENTER para continuar..."; read -r _ || true ;;
                0) return 0 ;;
                *) err "Opción no válida." ;;
            esac
        else
            case "$opt" in
                1) acc_start ;;
                2) menu_worlds ;;
                3) acc_config ;;
                4) acc_status; echo -n "  ENTER para continuar..."; read -r _ || true ;;
                0) return 0 ;;
                *) err "Opción no válida." ;;
            esac
        fi
    done
}

# ── CLI simple ─────────────────────────────────────
main() {
    case "${1:-}" in
        -h|--help|help)
            cat <<EOF
tmanage — gestión del servidor de Terraria

Uso:
    tmanage              Menú interactivo (recomendado)
    tmanage status       Estado del servidor y playit
    tmanage start        Arrancar servidor
    tmanage stop         Guardar y apagar
    tmanage restart      Guardar y reiniciar
    tmanage attach       Entrar a la consola

En modo no interactivo (sin TTY) se acepta 'status' y poco más.
EOF
            exit 0
            ;;
    esac

    requiere_instalacion

    case "${1:-}" in
        status)  acc_status ;;
        start)   acc_start ;;
        stop)    acc_stop ;;
        restart) acc_restart ;;
        attach)  acc_attach ;;
        "")      menu_principal ;;
        *)       err "Comando desconocido: $1"; echo "Prueba: tmanage --help"; exit 1 ;;
    esac
}

main "$@"
EOF
    chmod +x "$SERVER_SCRIPT_DIR/tmanage"
}

instalar_comandos() {
    mkdir -p "$PREFIX/bin" 2>/dev/null
    local fallo=0

    # tmanage primero: es el comando principal que verá el usuario.
    ln -sf "$SERVER_SCRIPT_DIR/tmanage" "$PREFIX/bin/tmanage" 2>/dev/null || fallo=1
    ln -sf "$SERVER_SCRIPT_DIR/tserver" "$PREFIX/bin/tserver" 2>/dev/null || fallo=1
    ln -sf "$SERVER_SCRIPT_DIR/tconfig" "$PREFIX/bin/tconfig" 2>/dev/null || fallo=1

    if [ "$fallo" = "1" ]; then
        warn "No se pudieron crear todos los enlaces. Añade a mano:"
        echo -e "      ${CYAN}export PATH=\"\$PATH:$SERVER_SCRIPT_DIR\"${NC}"
    else
        ok "Comandos disponibles: tmanage, tserver, tconfig"
    fi
}

crear_scripts_inicio() {
    seccion "Scripts de inicio"

    if ! mkdir -p "$SERVER_SCRIPT_DIR" "$WORLDS_DIR"; then
        err "No se pudo crear $SERVER_SCRIPT_DIR"
        hint "Comprueba permisos de $HOME y vuelve a ejecutar el script."
        exit 1
    fi

    crear_tconfig
    crear_tserver
    crear_runner
    crear_lanzadores
    crear_tmanage
    instalar_comandos
}

# ═══════════════════════════════════════════════════
#   PANTALLA FINAL
# ═══════════════════════════════════════════════════

pantalla_final() {
    local preservar_pantalla="${1:-0}"
    [ "$preservar_pantalla" = "1" ] || limpiar_pantalla

    local cmd_inst
    cmd_inst=$(nombre_propio)

    echo ""
    echo -e "  ${BOLD}${LGREEN}✓ Instalación completada${NC}"
    echo ""
    echo -e "  ${DIM}─────────────────────────────────────────${NC}"
    echo ""

    # El mensaje principal: el comando que se usará a partir de ahora.
    echo -e "  ${BOLD}Usa ${CYAN}tmanage${NC}${BOLD} de aquí en adelante${NC}"
    echo ""
    echo -e "  Es un menú con todo lo que necesitas: arrancar, parar,"
    echo -e "  guardar, jugadores, mundos y configuración."
    echo ""
    echo -e "    ${CYAN}tmanage${NC}              abre el menú"
    echo -e "    ${CYAN}tmanage status${NC}       estado rápido sin entrar"
    echo ""

    # Estado de la configuración
    if [ -f "$CONFIG_FILE" ]; then
        echo -e "  ${GREEN}✓${NC} Configuración del servidor lista"
    else
        echo -e "  ${YELLOW}!${NC} Sin configuración todavía: el menú te pedirá crearla"
    fi
    if [ "$PLAYIT_OK" = "1" ]; then
        echo -e "  ${GREEN}✓${NC} playit.gg instalado"
    fi
    echo ""

    # Comandos avanzados en un bloque aparte, con etiqueta clara.
    echo -e "  ${DIM}─────────────────────────────────────────${NC}"
    echo -e "  ${DIM}Comandos avanzados (para scripting o control directo)${NC}"
    echo ""
    echo -e "    ${DIM}tserver${NC}             solo el servidor (sin playit)"
    echo -e "    ${DIM}tconfig${NC}             editar la configuración directamente"
    echo -e "    ${DIM}playit-cli status${NC}   estado del túnel de playit"
    echo ""
    echo -e "  ${DIM}─────────────────────────────────────────${NC}"
    echo -e "  ${DIM}Desinstalar${NC}"
    echo ""
    echo -e "    ${DIM}${cmd_inst} --uninstall${NC}         desinstalar"
    echo -e "    ${DIM}${cmd_inst} --uninstall --purge${NC} desinstalar + borrar mundos y configs"
    echo ""
    echo -e "  ${DIM}Logs: $LOG_FILE · $SERVER_LOG${NC}"
    echo ""
}

# ═══════════════════════════════════════════════════
#   MAIN
# ═══════════════════════════════════════════════════

main() {
    SKIP_PLAYIT=0
    SKIP_TMUX=0
    PURGE=0
    DO_UNINSTALL=0

    while [ $# -gt 0 ]; do
        case "$1" in
            -h|--help)     mostrar_ayuda; exit 0 ;;
            -v|--version)  echo "Terraria Server Installer — servidor ${TERRARIA_FULL}"; exit 0 ;;
            --no-playit)   SKIP_PLAYIT=1 ;;
            --no-tmux)     SKIP_TMUX=1 ;;
            --uninstall)   DO_UNINSTALL=1 ;;
            --purge)       PURGE=1 ;;
            *) err "Opción desconocida: $1"; mostrar_ayuda; exit 1 ;;
        esac
        shift
    done

    log "=== Instalación iniciada ==="

    if [ "$DO_UNINSTALL" = "1" ]; then
        desinstalar "$PURGE"
        exit $?
    fi
    [ "$PURGE" = "1" ] && warn "--purge solo tiene sentido junto a --uninstall."

    banner

    verificar_entorno
    instalar_dependencias
    instalar_terraria

    if [ "$SKIP_PLAYIT" = "1" ]; then
        seccion "playit.gg (omitido)"
    else
        instalar_playit
    fi

    crear_scripts_inicio

    # Configuración inicial: solo si aún no hay config y hay terminal.
    local config_ejecutada=0
    if [ "$SERVER_OK" = "1" ] && [ ! -f "$CONFIG_FILE" ] && [ -t 0 ]; then
        echo ""
        echo -e "  ${BOLD}${CYAN}Un último paso: crear la configuración${NC}"
        echo ""
        echo -e "  ${DIM}El menú de configuración te permite crear o elegir un${NC}"
        echo -e "  ${DIM}mundo, y ajustar jugadores, puerto, contraseña y MOTD.${NC}"
        echo -e "  ${DIM}Puedes dejar el mundo sin asignar: el servidor lo${NC}"
        echo -e "  ${DIM}preguntará en cada arranque.${NC}"
        echo ""
        if preguntar_si_no "¿Crear la configuración ahora?" 60; then
            "$SERVER_SCRIPT_DIR/tconfig"
            config_ejecutada=1
        else
            info "Puedes hacerlo después con: tmanage"
        fi
    elif [ ! -t 0 ] && [ "$SERVER_OK" = "1" ] && [ ! -f "$CONFIG_FILE" ]; then
        warn "Sin terminal interactiva. Configura el servidor con: tmanage"
    fi

    # Playit: pregunta solo si hay TTY.
    if [ "$PLAYIT_OK" = "1" ] && [ "$SKIP_PLAYIT" != "1" ] && [ -t 0 ]; then
        echo ""
        if preguntar_si_no "¿Configurar playit.gg ahora?" 45; then
            configurar_playit
        fi
    fi

    pantalla_final "$config_ejecutada"

    # Ofrecer entrar al menú principal.
    if [ -t 0 ] && [ "$SERVER_OK" = "1" ]; then
        echo ""
        if preguntar_si_no "¿Abrir tmanage ahora?" 45; then
            "$SERVER_SCRIPT_DIR/tmanage"
        fi
    fi

    echo ""
    log "=== Instalación finalizada ==="
}

main "$@"
