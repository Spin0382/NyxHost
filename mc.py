#!/usr/bin/env python3
# -*- coding: utf-8 -*-

# Gestor de servidor Minecraft para Termux
# Interfaz numérica con soporte para Paper, Fabric, Forge y NeoForge.

import os
import re
import sys
import json
import time
import shutil
import hashlib
import shlex
import socket
import subprocess
import tarfile
import urllib.request
import urllib.parse
import urllib.error
from pathlib import Path


def ensure_rich():
    try:
        import rich  # noqa: F401
    except Exception:
        print("Rich no está instalado.")
        answer = input("¿Instalar rich con pip? [Y/n]: ").strip().lower()

        if answer in ("", "y", "yes", "s", "si", "sí", "1"):
            try:
                subprocess.check_call([sys.executable, "-m", "pip", "install", "rich"])
            except Exception:
                print("No se pudo instalar rich.")
                sys.exit(1)
        else:
            print("Rich es necesario para esta interfaz.")
            sys.exit(1)


ensure_rich()

from rich.console import Console
from rich.table import Table
from rich.panel import Panel
from rich.progress import Progress
from rich import box


console = Console(force_terminal=sys.stdout.isatty())


def esc(value):
    return str(value).replace("[", "\\[")


def version_key(value):
    return [int(part) if part.isdigit() else 0 for part in re.split(r"[.\-+]", str(value))]


def now_stamp():
    return time.strftime("%Y%m%d_%H%M%S")


def safe_int(value, default=0):
    try:
        return int(value)
    except Exception:
        return default


class Manager:
    TMUX_SERVER = "mc_server"
    TMUX_PLAYIT = "mc_playit"
    TMUX_SCHEDULER = "mc_scheduler"

    def __init__(self):
        self.base = Path.home() / ".mcctrl"
        self.server_id = "default"
        self.server_base = self.base / "servers" / self.server_id
        self.root = self.server_base / "root"
        self.backups_dir = self.server_base / "backups"
        self.trash_dir = self.server_base / "trash"
        self.state_file = self.server_base / "state.json"
        self.pack_state_file = self.server_base / "pack_state.json"
        self.mods_meta_file = self.server_base / "mods_meta.json"
        self.jobs_file = self.server_base / "jobs.json"
        self.stop_flag = self.server_base / "stop_flag"
        self.logs_dir = self.root / "logs"
        self.props_file = self.root / "server.properties"

        self.state = self.default_state()
        self.ensure_dirs()
        self.load_state()

    # ------------------------------------------------------------------
    # Estado y directorios
    # ------------------------------------------------------------------

    def default_state(self):
        return {
            "name": "default",
            "loader": "",
            "minecraft_version": "",
            "loader_version": "",
            "server_jar": "server.jar",
            "installed": False,
            "port": 25565,
            "ram_min": "",
            "ram_max": "",
            "motd": "Servidor Termux",
            "max_players": 10,
            "difficulty": "hard",
            "gamemode": "survival",
            "online_mode": False,
            "whitelist": True,
            "view_distance": 6,
            "simulation_distance": 4,
            "pack_channels": ["release", "beta"],
            "watchdog": False,
            "playit_installed": False,
        }

    def ensure_dirs(self):
        self.server_base.mkdir(parents=True, exist_ok=True)
        self.backups_dir.mkdir(parents=True, exist_ok=True)
        self.trash_dir.mkdir(parents=True, exist_ok=True)

    def load_state(self):
        if self.state_file.exists():
            try:
                self.state.update(json.loads(self.state_file.read_text()))
            except Exception:
                pass

        self.state.setdefault("pack_channels", ["release", "beta"])
        self.state.setdefault("watchdog", False)
        self.state.setdefault("playit_installed", False)
        self.state.setdefault("loader_version", "")
        self.state.setdefault("server_jar", "server.jar")

    def save_state(self):
        self.state_file.write_text(json.dumps(self.state, indent=2, ensure_ascii=False))

    def content_dir(self):
        if self.state.get("loader") == "paper":
            return self.root / "plugins"

        return self.root / "mods"

    def content_count(self):
        directory = self.content_dir()

        if not directory.exists():
            return 0

        return len(list(directory.glob("*.jar")))

    # ------------------------------------------------------------------
    # Interfaz
    # ------------------------------------------------------------------

    def clear(self):
        if sys.stdout.isatty():
            print("\033[2J\033[3J\033[H", end="", flush=True)
        else:
            console.clear()

    def header_panel(self):
        table = Table.grid(padding=(0, 1))
        table.add_column(style="dim")
        table.add_column()
        table.add_column(style="dim")
        table.add_column()

        if not self.is_installed():
            table.add_row("Servidor", "No instalado", "Carpeta", str(self.root))
            console.print(Panel(table, title="Gestor de servidor", border_style="cyan"))
            return

        running = self.is_running()
        status = "[green]Activo[/green]" if running else "[red]Detenido[/red]"
        playit = "[green]Activo[/green]" if self.playit_running() else "[dim]Inactivo[/dim]"
        watchdog = "[green]Activo[/green]" if self.state.get("watchdog") else "[dim]Inactivo[/dim]"
        scheduler = "[green]Activo[/green]" if self.scheduler_running() else "[dim]Inactivo[/dim]"

        loader = self.state.get("loader") or "Sin loader"

        if self.state.get("loader_version"):
            loader += f" {self.state['loader_version']}"

        table.add_row(
            "Servidor", str(self.state.get("name", "default")),
            "Estado", status,
        )
        table.add_row(
            "Loader", loader,
            "Minecraft", str(self.state.get("minecraft_version", "?")),
        )
        table.add_row(
            "RAM", f"{self.state.get('ram_min','?')}/{self.state.get('ram_max','?')}",
            "Puerto", str(self.state.get("port", "?")),
        )
        table.add_row(
            "Playit", playit,
            "Watchdog", watchdog,
        )
        table.add_row(
            "Scheduler", scheduler,
            "Disco", f"{self.disk_free_gb()} GB",
        )

        console.print(Panel(table, title="Gestor de servidor", border_style="cyan"))

    def screen_header(self, title, crumbs=""):
        self.clear()
        self.header_panel()

        if crumbs:
            console.print(f"[dim]{esc(crumbs)}[/dim]")

        console.rule(f"[bold cyan]{esc(title)}[/bold cyan]")

    def menu(self, options, title="Menú"):
        valid = {str(option[0]) for option in options}

        table = Table(box=box.SQUARE, header_style="cyan", title=title, title_justify="left")
        table.add_column("Opción", justify="right", style="bold", width=6)
        table.add_column("Acción")
        table.add_column("Descripción", style="dim")

        for option in options:
            if len(option) == 2:
                number, label = option
                description = ""
            else:
                number, label, description = option

            table.add_row(str(number), label, description)

        console.print(table)
        choice = console.input("[cyan]Opción:[/cyan] ").strip()

        if choice not in valid:
            self.warn("Opción inválida.")
            time.sleep(0.7)

        return choice

    def ok(self, message):
        console.print(f"[green]Correcto:[/green] {esc(message)}")

    def warn(self, message):
        console.print(f"[yellow]Aviso:[/yellow] {esc(message)}")

    def error(self, message):
        console.print(f"[red]Error:[/red] {esc(message)}")

    def info(self, message):
        console.print(f"[cyan]Info:[/cyan] {esc(message)}")

    def pause(self):
        console.input("[dim]Pulsa Enter para continuar...[/dim]")

    def confirm(self, message, default=True):
        console.print(esc(message))

        if default:
            console.print("  1) Sí [predeterminado]")
            console.print("  0) No")
        else:
            console.print("  1) Sí")
            console.print("  0) No [predeterminado]")

        value = console.input("[cyan]Opción [1/0]:[/cyan] ").strip().lower()

        if value in ("1", "s", "si", "sí", "y", "yes"):
            return True

        if value in ("0", "n", "no"):
            return False

        return default

    def ask_int(self, prompt, default):
        while True:
            value = console.input(f"[cyan]{esc(prompt)} [{default}]:[/cyan] ").strip()

            if value == "":
                return default

            if value.isdigit():
                return int(value)

            self.warn("Introduce un número válido.")

    def ask_text(self, prompt, default=""):
        value = console.input(f"[cyan]{esc(prompt)} [{default}]:[/cyan] ").strip()
        return value if value else default

    # ------------------------------------------------------------------
    # Sistema
    # ------------------------------------------------------------------

    def run(self, args, capture=False, shell=False, check=False):
        try:
            return subprocess.run(
                args,
                shell=shell,
                text=True,
                capture_output=capture,
                check=check,
            )
        except subprocess.CalledProcessError as error:
            return error
        except Exception as error:
            class Result:
                returncode = 1
                stdout = ""
                stderr = str(error)

            return Result()

    def has_cmd(self, name):
        return shutil.which(name) is not None

    def disk_free_gb(self):
        try:
            usage = shutil.disk_usage(Path.home())
            return round(usage.free / (1024 ** 3), 1)
        except Exception:
            return 0

    def total_ram_mb(self):
        try:
            with open("/proc/meminfo", "r") as file:
                for line in file:
                    if line.startswith("MemTotal:"):
                        return int(line.split()[1]) // 1024
        except Exception:
            pass

        return 0

    def auto_ram(self):
        mb = self.total_ram_mb()

        if mb >= 8192:
            return "1G", "4G", "Excelente"
        if mb >= 6144:
            return "1G", "3G", "Muy buena"
        if mb >= 4096:
            return "512M", "2G", "Buena"
        if mb >= 3072:
            return "512M", "1500M", "Suficiente"
        if mb >= 2048:
            return "256M", "1G", "Ajustada"

        return "256M", "512M", "Baja"

    def java_candidates(self, version):
        parts = str(version).split(".")
        minor = safe_int(parts[1], 0) if len(parts) > 1 else 0
        patch = safe_int(parts[2], 0) if len(parts) > 2 else 0

        if minor >= 21 or (minor == 20 and patch >= 5):
            return ["openjdk-21", "openjdk-17"]

        if minor >= 17:
            return ["openjdk-17", "openjdk-21"]

        return ["openjdk-17", "openjdk-21"]

    def local_ip(self):
        try:
            sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            sock.connect(("8.8.8.8", 80))
            ip = sock.getsockname()[0]
            sock.close()
            return ip
        except Exception:
            return "127.0.0.1"

    # ------------------------------------------------------------------
    # Estado del servidor
    # ------------------------------------------------------------------

    def is_installed(self):
        if not self.state.get("installed") or not self.root.exists():
            return False

        jar = self.state.get("server_jar", "server.jar")

        return (
            (self.root / "run.sh").exists()
            or (self.root / jar).exists()
            or (self.root / "server.jar").exists()
            or any(self.root.glob("forge-*-universal.jar"))
            or any(self.root.glob("neoforge-*.jar"))
            or (self.root / "libraries").exists()
        )

    def tmux_session_exists(self, session):
        if not self.has_cmd("tmux"):
            return False

        result = self.run(["tmux", "has-session", "-t", session], capture=True)
        return getattr(result, "returncode", 1) == 0

    def is_running(self):
        if not self.tmux_session_exists(self.TMUX_SERVER):
            return False

        if self.has_cmd("pgrep"):
            patterns = [
                r"java.*server\.jar",
                r"java.*forge",
                r"java.*neoforge",
                str(self.root),
                r"java.*minecraft",
                r"bash.*run\.sh",
            ]

            for pattern in patterns:
                result = self.run(["pgrep", "-f", pattern], capture=True)
                output = getattr(result, "stdout", "") or ""

                if output.strip():
                    return True

            return False

        return True

    def playit_running(self):
        return self.tmux_session_exists(self.TMUX_PLAYIT)

    def scheduler_running(self):
        return self.tmux_session_exists(self.TMUX_SCHEDULER)

    # ------------------------------------------------------------------
    # Red, API y descargas
    # ------------------------------------------------------------------

    def api_get(self, url, retries=3):
        last_error = None

        for _ in range(retries):
            try:
                request = urllib.request.Request(url, headers={"User-Agent": "mc-manager/2.2"})
                with urllib.request.urlopen(request, timeout=30) as response:
                    return json.loads(response.read().decode())
            except Exception as error:
                last_error = error
                time.sleep(1)

        raise last_error

    def download_url(self, url, dest, sha256=None, retries=3):
        dest = Path(dest)
        dest.parent.mkdir(parents=True, exist_ok=True)

        if dest.exists() and sha256 and self.verify_sha256(dest, sha256):
            self.ok(f"El archivo ya existe y el checksum es correcto: {dest.name}")
            return True

        tmp = dest.with_suffix(dest.suffix + ".part")

        for attempt in range(1, retries + 1):
            try:
                request = urllib.request.Request(url, headers={"User-Agent": "mc-manager/2.2"})

                with urllib.request.urlopen(request, timeout=60) as response:
                    total = safe_int(response.headers.get("Content-Length"), 0)

                    if console.is_terminal and sys.stdout.isatty():
                        with Progress(transient=True) as progress:
                            task = progress.add_task(f"Descargando {dest.name}", total=total or None)

                            with open(tmp, "wb") as file:
                                while True:
                                    chunk = response.read(65536)
                                    if not chunk:
                                        break

                                    file.write(chunk)
                                    progress.update(task, advance=len(chunk))
                    else:
                        with open(tmp, "wb") as file:
                            while True:
                                chunk = response.read(65536)
                                if not chunk:
                                    break

                                file.write(chunk)

                if sha256 and not self.verify_sha256(tmp, sha256):
                    raise Exception("Checksum incorrecto")

                tmp.rename(dest)
                return True

            except urllib.error.HTTPError as error:
                if error.code == 404:
                    self.error("Recurso no encontrado (404).")
                    return False

                self.warn(f"Fallo en intento {attempt}/{retries}: {error}")
                time.sleep(2)

            except Exception as error:
                self.warn(f"Fallo en intento {attempt}/{retries}: {error}")
                time.sleep(2)

        if tmp.exists():
            tmp.unlink()

        return False

    def verify_sha256(self, path, expected):
        if not expected:
            return True

        digest = hashlib.sha256()

        with open(path, "rb") as file:
            while True:
                chunk = file.read(65536)
                if not chunk:
                    break
                digest.update(chunk)

        return digest.hexdigest().lower() == expected.lower()

    # ------------------------------------------------------------------
    # server.properties
    # ------------------------------------------------------------------

    def load_props(self):
        props = {}

        if not self.props_file.exists():
            return props

        for line in self.props_file.read_text().splitlines():
            line = line.strip()

            if not line or line.startswith("#"):
                continue

            if "=" in line:
                key, value = line.split("=", 1)
                props[key.strip()] = value.strip()

        return props

    def save_props(self, props):
        if self.props_file.exists():
            self.trash_path(self.props_file)

        lines = [
            "#Minecraft server properties",
            "#Editado por el gestor",
        ]

        for key, value in props.items():
            lines.append(f"{key}={value}")

        self.props_file.write_text("\n".join(lines) + "\n")

    def write_default_props(self):
        if self.props_file.exists():
            return

        props = {
            "server-port": self.state.get("port", 25565),
            "motd": self.state.get("motd", "Servidor Termux"),
            "max-players": self.state.get("max_players", 10),
            "difficulty": self.state.get("difficulty", "hard"),
            "gamemode": self.state.get("gamemode", "survival"),
            "level-name": "world",
            "online-mode": "true" if self.state.get("online_mode") else "false",
            "white-list": "true" if self.state.get("whitelist") else "false",
            "enforce-whitelist": "true" if self.state.get("whitelist") else "false",
            "view-distance": self.state.get("view_distance", 6),
            "simulation-distance": self.state.get("simulation_distance", 4),
            "spawn-protection": 16,
            "pvp": "true",
            "allow-flight": "false",
            "enable-command-block": "false",
            "max-tick-time": 60000,
            "network-compression-threshold": 256,
        }

        self.save_props(props)

    # ------------------------------------------------------------------
    # Papelera y archivos
    # ------------------------------------------------------------------

    def trash_path(self, path):
        path = Path(path)

        if not path.exists():
            return

        base_dest = self.trash_dir / f"{path.name}.{now_stamp()}"
        dest = base_dest
        counter = 1

        while dest.exists():
            dest = self.trash_dir / f"{base_dest.name}.{counter}"
            counter += 1

        shutil.move(str(path), str(dest))

    def file_manager(self, path=None):
        if not self.root.exists():
            self.warn("El servidor no está instalado.")
            self.pause()
            return

        current = Path(path or self.root).resolve()
        root_resolved = self.root.resolve()

        while True:
            if not str(current).startswith(str(root_resolved)):
                current = root_resolved

            try:
                rel = current.relative_to(root_resolved)
                rel_str = "/" if str(rel) == "." else f"/{rel}"
            except Exception:
                rel_str = "/"

            self.screen_header(f"Archivos: {rel_str}")

            entries = sorted(
                [item for item in current.iterdir() if not item.name.startswith(".")],
                key=lambda item: (item.is_file(), item.name.lower()),
            )

            table = Table(box=box.SQUARE, header_style="cyan", title="Contenido")
            table.add_column("Número", justify="right", style="bold")
            table.add_column("Tipo")
            table.add_column("Nombre")
            table.add_column("Tamaño", justify="right")

            for index, entry in enumerate(entries, 1):
                kind = "Carpeta" if entry.is_dir() else "Archivo"
                size = ""

                if entry.is_file():
                    size = f"{entry.stat().st_size // 1024} KB"

                table.add_row(str(index), kind, entry.name, size)

            console.print(table)
            console.print("[dim]Escribe un número para abrir. 8=Nueva carpeta, 9=Subir, 0=Volver.[/dim]")

            choice = console.input("[cyan]Selección:[/cyan] ").strip()

            if choice == "0":
                return

            if choice == "8":
                name = self.ask_text("Nombre de carpeta", "nueva_carpeta")

                try:
                    (current / name).mkdir(parents=True, exist_ok=True)
                    self.ok("Carpeta creada.")
                except Exception as error:
                    self.error(str(error))

                self.pause()
                continue

            if choice == "9":
                if current != root_resolved:
                    current = current.parent
                continue

            if choice.isdigit():
                index = int(choice)

                if 1 <= index <= len(entries):
                    selected = entries[index - 1]

                    if selected.is_dir():
                        current = selected.resolve()
                        continue

                    self.file_actions(selected)
                    continue

            self.warn("Opción inválida.")
            time.sleep(0.7)

    def file_actions(self, path):
        while True:
            self.screen_header(f"Archivo: {path.name}")

            options = [
                ("1", "Ver contenido", "Solo texto"),
                ("2", "Borrar", "Mueve a papelera"),
                ("3", "Renombrar", ""),
                ("0", "Volver", ""),
            ]

            choice = self.menu(options, title="Acciones de archivo")

            if choice == "0":
                return

            if choice == "1":
                self.view_file(path)
                self.pause()

            elif choice == "2":
                if self.confirm(f"¿Borrar {path.name}?", False):
                    self.trash_path(path)
                    self.ok("Archivo movido a papelera.")
                    self.pause()
                    return

            elif choice == "3":
                new_name = self.ask_text("Nuevo nombre", path.name)

                try:
                    path.rename(path.with_name(new_name))
                    self.ok("Archivo renombrado.")
                    self.pause()
                    return
                except Exception as error:
                    self.error(str(error))
                    self.pause()

    def view_file(self, path):
        try:
            if path.stat().st_size > 1_000_000:
                self.warn("El archivo es demasiado grande para ver aquí.")
                return

            with open(path, "rb") as file:
                chunk = file.read(1024)

            if b"\0" in chunk:
                self.warn("El archivo parece binario.")
                return

            text = path.read_text(errors="ignore").splitlines()[:200]
            content = "\n".join(esc(line) for line in text)

            console.print(Panel(content, title=path.name, border_style="cyan"))

        except Exception as error:
            self.error(str(error))

    # ------------------------------------------------------------------
    # Instalación
    # ------------------------------------------------------------------

    def install_wizard(self):
        self.screen_header("Instalar servidor")

        if not self.confirm("¿Crear servidor ahora?", True):
            return

        loader = self.choose_loader()
        if not loader:
            return

        version = self.choose_version(loader)
        if not version:
            return

        ram_min, ram_max, tag = self.auto_ram()

        table = Table(show_header=False, box=box.SQUARE)
        table.add_column(style="dim")
        table.add_column()
        table.add_row("RAM detectada", f"{self.total_ram_mb()} MB ({tag})")
        table.add_row("RAM recomendada", f"{ram_min} / {ram_max}")

        console.print(table)

        if self.confirm("¿Usar RAM recomendada?", True):
            self.state["ram_min"] = ram_min
            self.state["ram_max"] = ram_max
        else:
            self.state["ram_min"] = self.ask_text("RAM mínima", ram_min)
            self.state["ram_max"] = self.ask_text("RAM máxima", ram_max)

        self.state["loader"] = loader

        if loader == "neoforge":
            self.state["loader_version"] = version
            self.state["minecraft_version"] = self.neoforge_to_mc(version)
        else:
            self.state["minecraft_version"] = version
            self.state["loader_version"] = ""

        self.state["port"] = self.ask_int("Puerto", 25565)
        self.state["max_players"] = self.ask_int("Máximo de jugadores", 10)
        self.state["motd"] = self.choose_motd()
        self.state["online_mode"] = self.confirm("¿Online mode?", False)
        self.state["whitelist"] = self.confirm("¿Whitelist activada?", True)

        summary = Table(show_header=False, box=box.SQUARE)
        summary.add_column(style="dim")
        summary.add_column()
        summary.add_row("Loader", loader)
        summary.add_row("Minecraft", str(self.state["minecraft_version"]))

        if self.state.get("loader_version"):
            summary.add_row("Versión del loader", str(self.state["loader_version"]))

        summary.add_row("Puerto", str(self.state["port"]))
        summary.add_row("RAM", f"{self.state['ram_min']} / {self.state['ram_max']}")
        summary.add_row("Carpeta", str(self.root))

        console.print(summary)

        if not self.confirm("¿Instalar?", True):
            self.warn("Instalación cancelada.")
            self.pause()
            return

        self.install_server(loader, version)

    def choose_loader(self):
        while True:
            self.screen_header("Tipo de servidor")

            options = [
                ("1", "Paper", "Vanilla optimizada y plugins"),
                ("2", "Fabric", "Mods ligeros"),
                ("3", "Forge", "Mods clásicos"),
                ("4", "NeoForge", "Fork moderno de Forge"),
                ("0", "Cancelar", ""),
            ]

            choice = self.menu(options, title="Loader")

            if choice == "0":
                return ""

            loader = {
                "1": "paper",
                "2": "fabric",
                "3": "forge",
                "4": "neoforge",
            }.get(choice)

            if loader:
                return loader

    def choose_version(self, loader):
        while True:
            self.screen_header("Versión")

            try:
                if loader == "paper":
                    data = self.api_get("https://api.papermc.io/v2/projects/paper")
                    versions = data.get("versions", [])[:20]
                elif loader == "fabric":
                    data = self.api_get("https://meta.fabricmc.net/v2/versions/game")
                    versions = [item["version"] for item in data if item.get("stable")][:20]
                elif loader == "forge":
                    versions = self.forge_versions()[:20]
                elif loader == "neoforge":
                    versions = self.neoforge_versions()[:20]
                else:
                    versions = []
            except Exception as error:
                self.error(f"No se pudieron obtener versiones: {error}")
                self.pause()
                return ""

            table = Table(box=box.SQUARE, header_style="cyan", title="Versiones disponibles")
            table.add_column("Número", justify="right", style="bold")
            table.add_column("Versión")

            for index, version in enumerate(versions, 1):
                table.add_row(str(index), version)

            console.print(table)
            console.print("[dim]Puedes escribir un número o una versión exacta. 0=Cancelar.[/dim]")

            choice = console.input("[cyan]Selección:[/cyan] ").strip()

            if choice == "0" or choice == "":
                return ""

            if choice.isdigit():
                index = int(choice)

                if 1 <= index <= len(versions):
                    return versions[index - 1]

            if re.match(r"^\d+\.\d+(\.\d+)?$", choice):
                return choice

            self.warn("Versión inválida.")
            time.sleep(0.7)

    def choose_motd(self):
        templates = [
            "Servidor Termux",
            "Survival con amigos",
            "Servidor privado",
            "Minecraft Android",
        ]

        while True:
            self.screen_header("MOTD")

            table = Table(box=box.SQUARE, header_style="cyan", title="Plantillas")
            table.add_column("Número", justify="right", style="bold")
            table.add_column("MOTD")

            for index, template in enumerate(templates, 1):
                table.add_row(str(index), template)

            console.print(table)
            console.print("  9) Personalizado")
            console.print("  0) Cancelar")

            choice = console.input("[cyan]Opción:[/cyan] ").strip()

            if choice == "0":
                return templates[0]

            if choice == "9":
                return self.ask_text("MOTD personalizado", "Servidor Termux")

            if choice.isdigit() and 1 <= int(choice) <= len(templates):
                return templates[int(choice) - 1]

            self.warn("Opción inválida.")
            time.sleep(0.7)

    def install_server(self, loader, version):
        self.state["loader"] = loader

        if loader == "neoforge":
            version = self.resolve_neoforge_version(version)

            if str(version).startswith("1."):
                self.error("No se encontró una versión de NeoForge para ese Minecraft.")
                self.pause()
                return

            self.state["loader_version"] = version
            self.state["minecraft_version"] = self.neoforge_to_mc(version)
        else:
            self.state["minecraft_version"] = version
            self.state["loader_version"] = ""

        self.save_state()

        self.ensure_tmux()

        if not self.ensure_java(version):
            self.error("Java es necesario para instalar y ejecutar el servidor.")
            self.pause()
            return

        self.root.mkdir(parents=True, exist_ok=True)

        self.info("Descargando servidor...")

        result = False

        if loader == "paper":
            result = self.install_paper(version)
        elif loader == "fabric":
            result = self.install_fabric(version)
        elif loader == "forge":
            result = self.install_forge(version)
        elif loader == "neoforge":
            result = self.install_neoforge(version)

        if not result:
            self.error("No se pudo instalar el servidor.")
            self.pause()
            return

        self.detect_server_jar()

        jar = self.state.get("server_jar", "server.jar")

        if jar != "run.sh" and not (self.root / jar).exists() and not (self.root / "server.jar").exists():
            self.error("No se encontró el archivo de arranque del servidor.")
            self.pause()
            return

        self.write_default_props()
        (self.root / "eula.txt").write_text("eula=true\n")

        self.state["installed"] = True
        self.save_state()

        self.ok("Servidor instalado.")
        self.pause()

    def detect_server_jar(self):
        if not self.root.exists():
            self.state["server_jar"] = "server.jar"
            return

        if (self.root / "run.sh").exists():
            jar = "run.sh"
        elif (self.root / "server.jar").exists():
            jar = "server.jar"
        else:
            forge_jars = sorted(self.root.glob("forge-*-universal.jar"))
            neo_jars = sorted(self.root.glob("neoforge-*.jar"))

            if forge_jars:
                jar = forge_jars[0].name
            elif neo_jars:
                jar = neo_jars[0].name
            else:
                jar = "server.jar"

        self.state["server_jar"] = jar

    def install_paper(self, version):
        try:
            builds = self.api_get(f"https://api.papermc.io/v2/projects/paper/versions/{version}/builds")
            build = builds["builds"][-1]["build"]

            url = (
                f"https://api.papermc.io/v2/projects/paper/versions/{version}/"
                f"builds/{build}/downloads/paper-{version}-{build}.jar"
            )

            return self.download_url(url, self.root / "server.jar")

        except Exception as error:
            self.error(str(error))
            return False

    def install_fabric(self, version):
        try:
            loader_data = self.api_get("https://meta.fabricmc.net/v2/versions/loader")
            loader_version = next(
                (item["version"] for item in loader_data if item.get("stable")),
                loader_data[0]["version"],
            )

            installer_data = self.api_get("https://meta.fabricmc.net/v2/versions/installer")
            installer_version = next(
                (item["version"] for item in installer_data if item.get("stable")),
                installer_data[0]["version"],
            )

            url = (
                f"https://meta.fabricmc.net/v2/versions/loader/"
                f"{version}/{loader_version}/{installer_version}/server/jar"
            )

            return self.download_url(url, self.root / "server.jar")

        except Exception as error:
            self.error(str(error))
            return False

    def forge_versions(self):
        data = self.api_get("https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json")
        promos = data.get("promos", {})
        versions = set()

        for key in promos.keys():
            match = re.match(r"^(\d+\.\d+(?:\.\d+)?)-(recommended|latest)$", key)

            if match:
                versions.add(match.group(1))

        return sorted(list(versions), key=version_key, reverse=True)

    def neoforge_versions(self):
        data = self.api_get("https://maven.neoforged.net/api/maven/versions/releases/net/neoforged/neoforge")

        if isinstance(data, dict):
            versions = data.get("versions", [])
        else:
            versions = data

        versions = [
            version for version in versions
            if isinstance(version, str)
            and not re.search(r"alpha|beta|rc", version, re.I)
        ]

        return sorted(versions, key=version_key, reverse=True)

    def resolve_neoforge_version(self, version):
        if not str(version).startswith("1."):
            return version

        parts = str(version).split(".")
        major = safe_int(parts[1], 0) if len(parts) > 1 else 0
        minor = safe_int(parts[2], 0) if len(parts) > 2 else 0
        prefix = f"{major}.{minor}."

        try:
            for candidate in self.neoforge_versions():
                if candidate.startswith(prefix):
                    return candidate
        except Exception:
            pass

        return version

    def neoforge_to_mc(self, neoforge_version):
        parts = str(neoforge_version).split(".")
        major = safe_int(parts[0], 0)
        minor = safe_int(parts[1], 0) if len(parts) > 1 else 0

        if major == 0:
            return str(neoforge_version)

        if minor == 0:
            return f"1.{major}"

        return f"1.{major}.{minor}"

    def install_forge(self, mc_version):
        try:
            data = self.api_get("https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json")
            promos = data.get("promos", {})

            forge_version = promos.get(f"{mc_version}-recommended") or promos.get(f"{mc_version}-latest")

            if not forge_version:
                self.error(f"No hay Forge para Minecraft {mc_version}.")
                return False

            self.state["loader_version"] = forge_version
            self.save_state()

            full_version = f"{mc_version}-{forge_version}"
            url = f"https://maven.minecraftforge.net/net/minecraftforge/forge/{full_version}/forge-{full_version}-installer.jar"
            installer = self.root / "forge-installer.jar"

            if not self.download_url(url, installer):
                return False

            with console.status("Instalando Forge..."):
                result = self.run(
                    ["java", "-jar", str(installer), "--installServer", str(self.root)],
                    capture=True,
                )

            if installer.exists():
                installer.unlink()

            if getattr(result, "returncode", 1) != 0:
                self.error("El instalador de Forge falló.")

                stderr = getattr(result, "stderr", "") or ""
                if stderr:
                    console.print(esc(stderr[-1500:]))

                return False

            return (
                (self.root / "run.sh").exists()
                or (self.root / "server.jar").exists()
                or bool(list(self.root.glob("forge-*-universal.jar")))
            )

        except Exception as error:
            self.error(str(error))
            return False

    def install_neoforge(self, neoforge_version):
        try:
            url = (
                f"https://maven.neoforged.net/releases/net/neoforged/neoforge/"
                f"{neoforge_version}/neoforge-{neoforge_version}-installer.jar"
            )

            installer = self.root / "neoforge-installer.jar"

            if not self.download_url(url, installer):
                return False

            with console.status("Instalando NeoForge..."):
                result = self.run(
                    ["java", "-jar", str(installer), "--install-server", str(self.root)],
                    capture=True,
                )

                if getattr(result, "returncode", 1) != 0:
                    result = self.run(
                        ["java", "-jar", str(installer), "--installServer", str(self.root)],
                        capture=True,
                    )

            if installer.exists():
                installer.unlink()

            if getattr(result, "returncode", 1) != 0:
                self.error("El instalador de NeoForge falló.")

                stderr = getattr(result, "stderr", "") or ""
                if stderr:
                    console.print(esc(stderr[-1500:]))

                return False

            return (
                (self.root / "run.sh").exists()
                or (self.root / "server.jar").exists()
                or bool(list(self.root.glob("neoforge-*.jar")))
            )

        except Exception as error:
            self.error(str(error))
            return False

    def ensure_tmux(self):
        if self.has_cmd("tmux"):
            return True

        if self.has_cmd("pkg"):
            if self.confirm("tmux no está instalado. ¿Instalar tmux?", True):
                with console.status("Instalando tmux..."):
                    self.run(["pkg", "install", "-y", "tmux"])

                return self.has_cmd("tmux")

        self.warn("No se encontró pkg para instalar tmux.")
        return False

    def ensure_java(self, version):
        if self.has_cmd("java"):
            return True

        if not self.has_cmd("pkg"):
            self.warn("No se encontró pkg para instalar Java.")
            return False

        if not self.confirm("Java no está instalado. ¿Instalar Java?", True):
            self.warn("Java no instalado.")
            return False

        candidates = self.java_candidates(version)

        for package in candidates:
            with console.status(f"Instalando {package}..."):
                self.run(["pkg", "install", "-y", package], capture=True)

            if self.has_cmd("java"):
                self.ok(f"Java instalado: {package}")

                parts = str(version).split(".")
                minor = safe_int(parts[1], 0) if len(parts) > 1 else 0

                if minor <= 16:
                    self.warn("Versiones antiguas de Minecraft o Forge pueden requerir Java 8 u 11.")

                return True

        self.error("No se pudo instalar Java.")
        return False

    # ------------------------------------------------------------------
    # Control del servidor
    # ------------------------------------------------------------------

    def create_stop_flag(self):
        self.stop_flag.write_text("stop\n")

    def remove_stop_flag(self):
        if self.stop_flag.exists():
            self.stop_flag.unlink()

    def build_start_command(self, use_watchdog):
        wake_start = "command -v termux-wake-lock >/dev/null 2>&1 && termux-wake-lock || true"
        wake_end = "command -v termux-wake-unlock >/dev/null 2>&1 && termux-wake-unlock || true"

        java_opts = (
            f"-Xms{self.state.get('ram_min','256M')} "
            f"-Xmx{self.state.get('ram_max','512M')} "
            f"-XX:+UseG1GC"
        )

        if (self.root / "run.sh").exists():
            game_cmd = f'JAVA_TOOL_OPTIONS="{java_opts}" bash run.sh'
        else:
            jar = self.state.get("server_jar", "server.jar")

            if not (self.root / jar).exists() and (self.root / "server.jar").exists():
                jar = "server.jar"

            game_cmd = f"java {java_opts} -jar {shlex.quote(jar)} nogui"

        base = (
            f"cd {shlex.quote(str(self.root))} && "
            f"{wake_start}; "
            f"{game_cmd}; "
            f"{wake_end}"
        )

        if use_watchdog:
            return (
                f"while [ ! -f {shlex.quote(str(self.stop_flag))} ]; do "
                f"{base}; "
                f"echo '[watchdog] Servidor detenido. Reiniciando en 10 segundos...'; "
                f"sleep 10; "
                f"done"
            )

        return base

    def start_server(self, interactive=True, watchdog=None):
        if not self.is_installed():
            if interactive:
                self.warn("El servidor no está instalado.")
                self.pause()
            return

        if self.is_running():
            if interactive:
                self.warn("El servidor ya está activo.")
                self.pause()
            return

        if not self.has_cmd("tmux"):
            self.ensure_tmux()

            if not self.has_cmd("tmux"):
                if interactive:
                    self.error("tmux es necesario para ejecutar el servidor en segundo plano.")
                    self.pause()
                return

        if not (self.root / "run.sh").exists():
            jar = self.state.get("server_jar", "server.jar")

            if not (self.root / jar).exists():
                self.detect_server_jar()
                self.save_state()

                jar = self.state.get("server_jar", "server.jar")

                if not (self.root / jar).exists() and not (self.root / "server.jar").exists():
                    if interactive:
                        self.error("No se encontró el archivo de arranque del servidor.")
                        self.pause()
                    return

        if interactive:
            self.screen_header("Iniciar servidor")

            choice = self.menu(
                [
                    ("1", "Normal", ""),
                    ("2", "Con watchdog", "Reinicia si se cae"),
                    ("0", "Cancelar", ""),
                ],
                title="Modo de inicio",
            )

            if choice == "0":
                return

            use_watchdog = choice == "2"
        else:
            use_watchdog = bool(self.state.get("watchdog")) if watchdog is None else watchdog

        if watchdog is not None:
            use_watchdog = watchdog

        self.remove_stop_flag()

        self.run(["tmux", "kill-session", "-t", self.TMUX_SERVER], capture=True)
        self.run(["tmux", "new-session", "-d", "-s", self.TMUX_SERVER])

        command = self.build_start_command(use_watchdog)
        self.run(["tmux", "send-keys", "-t", self.TMUX_SERVER, command, "Enter"])

        if interactive:
            self.ok("Servidor iniciado.")

            if use_watchdog:
                self.info("Watchdog activo en esta sesión.")

            self.pause()

    def stop_server(self, interactive=True):
        if not self.is_running():
            if interactive:
                self.warn("El servidor no está activo.")
                self.pause()
            return

        self.create_stop_flag()
        self.run(["tmux", "send-keys", "-t", self.TMUX_SERVER, "stop", "Enter"])

        for _ in range(30):
            if not self.is_running():
                break
            time.sleep(1)

        self.run(["tmux", "kill-session", "-t", self.TMUX_SERVER], capture=True)
        self.remove_stop_flag()

        if interactive:
            self.ok("Servidor detenido.")
            self.pause()

    def restart_server(self, interactive=True):
        if self.is_running():
            self.stop_server(interactive=False)

        self.start_server(interactive=False)

        if interactive:
            self.ok("Servidor reiniciado.")
            self.pause()

    def console_attach(self):
        if not self.is_running():
            self.warn("El servidor no está activo.")
            self.pause()
            return

        self.run(["tmux", "attach", "-t", self.TMUX_SERVER])

    def send_server_command(self, command):
        if not self.is_running():
            self.warn("El servidor no está activo.")
            return False

        self.run(["tmux", "send-keys", "-t", self.TMUX_SERVER, command, "Enter"])
        self.ok(f"Comando enviado: {command}")
        return True

    # ------------------------------------------------------------------
    # Aplicación y menú principal
    # ------------------------------------------------------------------

    def run_app(self):
        while True:
            if not self.is_installed():
                self.screen_header("Bienvenido")

                choice = self.menu(
                    [
                        ("1", "Instalar servidor", ""),
                        ("0", "Salir", ""),
                    ],
                    title="Inicio",
                )

                if choice == "1":
                    self.install_wizard()
                elif choice == "0":
                    break

                continue

            if not self.main_menu():
                break

    def main_menu(self):
        self.screen_header("Menú principal")

        if self.is_running():
            options = [
                ("1", "Consola", "tmux attach"),
                ("2", "Reiniciar", ""),
                ("3", "Detener", ""),
                ("4", "Estado", ""),
                ("5", "Configuración", "server.properties"),
                ("6", "Jugadores", "OP, whitelist, ban"),
                ("7", "Mundo", "Backup y borrado"),
                ("8", "Mods/Plugins", ""),
                ("9", "Backups", ""),
                ("10", "Logs", ""),
                ("11", "Archivos", ""),
                ("12", "Red y playit.gg", ""),
                ("13", "Herramientas", ""),
                ("14", "Tareas programadas", ""),
                ("0", "Salir", ""),
            ]
        else:
            options = [
                ("1", "Iniciar", ""),
                ("2", "Estado", ""),
                ("3", "Configuración", ""),
                ("4", "Jugadores", ""),
                ("5", "Mundo", ""),
                ("6", "Mods/Plugins", ""),
                ("7", "Backups", ""),
                ("8", "Logs", ""),
                ("9", "Archivos", ""),
                ("10", "Red y playit.gg", ""),
                ("11", "Herramientas", ""),
                ("12", "Tareas programadas", ""),
                ("0", "Salir", ""),
            ]

        choice = self.menu(options, title="Principal")

        if self.is_running():
            if choice == "1":
                self.console_attach()
            elif choice == "2":
                self.restart_server()
            elif choice == "3":
                self.stop_server()
            elif choice == "4":
                self.status_page()
            elif choice == "5":
                self.config_menu()
            elif choice == "6":
                self.players_menu()
            elif choice == "7":
                self.world_menu()
            elif choice == "8":
                self.mods_menu()
            elif choice == "9":
                self.backups_menu()
            elif choice == "10":
                self.logs_menu()
            elif choice == "11":
                self.file_manager()
            elif choice == "12":
                self.network_menu()
            elif choice == "13":
                self.tools_menu()
            elif choice == "14":
                self.scheduler_menu()
            elif choice == "0":
                return False
        else:
            if choice == "1":
                self.start_server()
            elif choice == "2":
                self.status_page()
            elif choice == "3":
                self.config_menu()
            elif choice == "4":
                self.players_menu()
            elif choice == "5":
                self.world_menu()
            elif choice == "6":
                self.mods_menu()
            elif choice == "7":
                self.backups_menu()
            elif choice == "8":
                self.logs_menu()
            elif choice == "9":
                self.file_manager()
            elif choice == "10":
                self.network_menu()
            elif choice == "11":
                self.tools_menu()
            elif choice == "12":
                self.scheduler_menu()
            elif choice == "0":
                return False

        return True

    # ------------------------------------------------------------------
    # Estado
    # ------------------------------------------------------------------

    def status_page(self):
        self.screen_header("Estado")

        props = self.load_props()
        pack = self.load_pack_state()
        mods = pack.get("mods", {})
        installed = sum(1 for item in mods.values() if item.get("status") == "installed")
        failed = sum(1 for item in mods.values() if item.get("status") == "failed")

        table = Table(show_header=False, box=box.SQUARE)
        table.add_column(style="dim")
        table.add_column()

        table.add_row("Servidor", str(self.state.get("name", "default")))
        table.add_row("Loader", str(self.state.get("loader", "?")))
        table.add_row("Versión del loader", str(self.state.get("loader_version", "")))
        table.add_row("Minecraft", str(self.state.get("minecraft_version", "?")))
        table.add_row("Arranque", str(self.state.get("server_jar", "?")))
        table.add_row("Estado", "Activo" if self.is_running() else "Detenido")
        table.add_row("RAM", f"{self.state.get('ram_min','?')} / {self.state.get('ram_max','?')}")
        table.add_row("Puerto", str(props.get("server-port", self.state.get("port", "?"))))
        table.add_row("MOTD", str(props.get("motd", self.state.get("motd", "?"))))
        table.add_row("Máximo de jugadores", str(props.get("max-players", self.state.get("max_players", "?"))))
        table.add_row("Dificultad", str(props.get("difficulty", self.state.get("difficulty", "?"))))
        table.add_row("Gamemode", str(props.get("gamemode", self.state.get("gamemode", "?"))))
        table.add_row("Whitelist", str(props.get("white-list", "true" if self.state.get("whitelist") else "false")))
        table.add_row("Online mode", str(props.get("online-mode", "false")))
        table.add_row("View distance", str(props.get("view-distance", self.state.get("view_distance", "?"))))
        table.add_row("Simulation distance", str(props.get("simulation-distance", self.state.get("simulation_distance", "?"))))
        table.add_row("Contenido instalado", str(self.content_count()))
        table.add_row("Playit", "Activo" if self.playit_running() else "Inactivo")
        table.add_row("Watchdog", "Activo" if self.state.get("watchdog") else "Inactivo")
        table.add_row("Scheduler", "Activo" if self.scheduler_running() else "Inactivo")
        table.add_row("Disco libre", f"{self.disk_free_gb()} GB")
        table.add_row("Pack de optimización", f"{installed} instalados, {failed} fallidos")
        table.add_row("Carpeta", str(self.root))

        console.print(table)
        self.pause()

    # ------------------------------------------------------------------
    # Configuración
    # ------------------------------------------------------------------

    def config_menu(self):
        while True:
            props = self.load_props()
            self.screen_header("Configuración")

            options = [
                ("1", f"MOTD: {props.get('motd','?')}", ""),
                ("2", f"Puerto: {props.get('server-port','?')}", ""),
                ("3", f"Máximo de jugadores: {props.get('max-players','?')}", ""),
                ("4", f"Dificultad: {props.get('difficulty','?')}", ""),
                ("5", f"Gamemode: {props.get('gamemode','?')}", ""),
                ("6", f"Whitelist: {props.get('white-list','?')}", ""),
                ("7", f"Online mode: {props.get('online-mode','?')}", ""),
                ("8", f"View distance: {props.get('view-distance','?')}", ""),
                ("9", f"Simulation distance: {props.get('simulation-distance','?')}", ""),
                ("10", "Más opciones", ""),
                ("0", "Volver", ""),
            ]

            choice = self.menu(options, title="server.properties")

            if choice == "0":
                return
            elif choice == "1":
                self.edit_motd(props)
            elif choice == "2":
                self.edit_int(props, "server-port", "Puerto", 25565)
            elif choice == "3":
                self.edit_int(props, "max-players", "Máximo de jugadores", 10)
            elif choice == "4":
                self.edit_enum(props, "difficulty", "Dificultad", ["peaceful", "easy", "normal", "hard"])
            elif choice == "5":
                self.edit_enum(props, "gamemode", "Gamemode", ["survival", "creative", "adventure", "spectator"])
            elif choice == "6":
                self.edit_bool(props, "white-list", "Whitelist")
            elif choice == "7":
                self.edit_bool(props, "online-mode", "Online mode")
            elif choice == "8":
                self.edit_int(props, "view-distance", "View distance", 6)
            elif choice == "9":
                self.edit_int(props, "simulation-distance", "Simulation distance", 4)
            elif choice == "10":
                self.config_advanced(props)

    def config_advanced(self, props):
        while True:
            self.screen_header("Configuración avanzada")

            options = [
                ("1", f"PvP: {props.get('pvp','?')}", ""),
                ("2", f"Spawn protection: {props.get('spawn-protection','?')}", ""),
                ("3", f"Allow flight: {props.get('allow-flight','?')}", ""),
                ("4", f"Command blocks: {props.get('enable-command-block','?')}", ""),
                ("5", f"Max tick time: {props.get('max-tick-time','?')}", ""),
                ("0", "Volver", ""),
            ]

            choice = self.menu(options, title="Avanzado")

            if choice == "0":
                return
            elif choice == "1":
                self.edit_bool(props, "pvp", "PvP")
            elif choice == "2":
                self.edit_int(props, "spawn-protection", "Spawn protection", 16)
            elif choice == "3":
                self.edit_bool(props, "allow-flight", "Allow flight")
            elif choice == "4":
                self.edit_bool(props, "enable-command-block", "Command blocks")
            elif choice == "5":
                self.edit_int(props, "max-tick-time", "Max tick time", 60000)

    def edit_motd(self, props):
        templates = [
            "Servidor Termux",
            "Survival con amigos",
            "Servidor privado",
            "Minecraft Android",
        ]

        self.screen_header("MOTD")

        table = Table(box=box.SQUARE, header_style="cyan", title="Plantillas")
        table.add_column("Número", justify="right", style="bold")
        table.add_column("MOTD")

        for index, template in enumerate(templates, 1):
            table.add_row(str(index), template)

        console.print(table)
        console.print("  9) Personalizado")
        console.print("  0) Cancelar")

        choice = console.input("[cyan]Opción:[/cyan] ").strip()

        if choice == "0":
            return

        if choice == "9":
            value = self.ask_text("MOTD", props.get("motd", "Servidor Termux"))
        elif choice.isdigit() and 1 <= int(choice) <= len(templates):
            value = templates[int(choice) - 1]
        else:
            return

        props["motd"] = value
        self.save_props(props)

        self.state["motd"] = value
        self.save_state()

        self.ok("MOTD actualizado.")
        self.warn("Requiere reinicio para aplicarse.")
        self.pause()

    def edit_int(self, props, key, label, default):
        current = safe_int(props.get(key, default), default)
        value = self.ask_int(label, current)

        props[key] = value
        self.save_props(props)

        if key == "server-port":
            self.state["port"] = value
            self.save_state()

        self.ok(f"{label} actualizado.")
        self.warn("Algunos cambios requieren reinicio.")
        self.pause()

    def edit_enum(self, props, key, label, values):
        self.screen_header(label)

        current = props.get(key, values[0])

        table = Table(box=box.SQUARE, header_style="cyan", title=label)
        table.add_column("Número", justify="right", style="bold")
        table.add_column("Valor")

        for index, value in enumerate(values, 1):
            mark = "*" if value == current else " "
            table.add_row(f"{mark}{index}", value)

        console.print(table)
        console.print("  0) Cancelar")

        choice = console.input("[cyan]Opción:[/cyan] ").strip()

        if choice == "0" or not choice.isdigit():
            return

        index = int(choice)

        if 1 <= index <= len(values):
            props[key] = values[index - 1]
            self.save_props(props)
            self.ok(f"{label} actualizado.")
            self.pause()

    def edit_bool(self, props, key, label):
        current = props.get(key, "false") == "true"
        new_value = not current

        props[key] = "true" if new_value else "false"

        if key == "white-list":
            props["enforce-whitelist"] = props[key]
            self.state["whitelist"] = new_value
            self.save_state()

        if key == "online-mode":
            self.state["online_mode"] = new_value
            self.save_state()

        self.save_props(props)
        self.ok(f"{label} cambiado a {'ON' if new_value else 'OFF'}.")
        self.pause()

    # ------------------------------------------------------------------
    # Jugadores
    # ------------------------------------------------------------------

    def players_menu(self):
        while True:
            self.screen_header("Jugadores")

            options = [
                ("1", "Listar jugadores", "list"),
                ("2", "Dar OP", "op"),
                ("3", "Quitar OP", "deop"),
                ("4", "Añadir whitelist", "whitelist add"),
                ("5", "Quitar whitelist", "whitelist remove"),
                ("6", "Banear", "ban"),
                ("7", "Desbanear", "pardon"),
                ("8", "Expulsar", "kick"),
                ("0", "Volver", ""),
            ]

            choice = self.menu(options, title="Jugadores")

            if choice == "0":
                return

            if choice == "1":
                if self.send_server_command("list"):
                    self.info("Mira la consola para ver la salida.")
                self.pause()
                continue

            name = self.ask_text("Nombre del jugador", "")

            if not name:
                continue

            commands = {
                "2": f"op {name}",
                "3": f"deop {name}",
                "4": f"whitelist add {name}",
                "5": f"whitelist remove {name}",
                "6": f"ban {name}",
                "7": f"pardon {name}",
                "8": f"kick {name}",
            }

            command = commands.get(choice)

            if command:
                if self.send_server_command(command):
                    self.info("Mira la consola para ver la salida.")
                self.pause()

    # ------------------------------------------------------------------
    # Mundo
    # ------------------------------------------------------------------

    def world_menu(self):
        while True:
            self.screen_header("Mundo")

            options = [
                ("1", "Ver tamaño del mundo", ""),
                ("2", "Backup del mundo", ""),
                ("3", "Borrar mundo", "Peligroso"),
                ("4", "Regenerar mundo", "Peligroso"),
                ("0", "Volver", ""),
            ]

            choice = self.menu(options, title="Mundo")

            if choice == "0":
                return
            elif choice == "1":
                self.world_size()
                self.pause()
            elif choice == "2":
                self.create_backup(prefix="world", interactive=True)
            elif choice == "3":
                self.delete_world(regenerate=False)
            elif choice == "4":
                self.delete_world(regenerate=True)

    def world_dirs(self):
        return [
            self.root / "world",
            self.root / "world_nether",
            self.root / "world_the_end",
        ]

    def world_size(self):
        if self.has_cmd("du"):
            total_kb = 0

            for directory in self.world_dirs():
                if not directory.exists():
                    continue

                result = self.run(["du", "-sk", str(directory)], capture=True)
                output = getattr(result, "stdout", "") or ""

                try:
                    total_kb += int(output.strip().splitlines()[0].split()[0])
                except Exception:
                    pass

            mb = total_kb / 1024
            self.info(f"Tamaño del mundo: {mb:.1f} MB")
            return

        total = 0

        for directory in self.world_dirs():
            if directory.exists():
                for path in directory.rglob("*"):
                    try:
                        if path.is_file():
                            total += path.stat().st_size
                    except Exception:
                        pass

        mb = total / (1024 * 1024)
        self.info(f"Tamaño del mundo: {mb:.1f} MB")

    def delete_world(self, regenerate=False):
        title = "Regenerar mundo" if regenerate else "Borrar mundo"
        self.screen_header(title)

        table = Table(show_header=False, box=box.SQUARE)
        table.add_column(style="red")

        for directory in self.world_dirs():
            table.add_row(f"- {directory.name}")

        console.print(table)

        if not self.confirm("¿Continuar?", False):
            return

        if not self.confirm("Confirmación final. ¿Sí?", False):
            return

        if self.is_running():
            self.info("Deteniendo servidor...")
            self.stop_server(interactive=False)

        self.info("Creando backup previo...")
        backup = self.create_backup(prefix="pre_world_delete", interactive=False)

        if backup is None:
            if not self.confirm("No se pudo crear backup previo. ¿Continuar igualmente?", False):
                return

        for directory in self.world_dirs():
            if directory.exists():
                shutil.rmtree(directory, ignore_errors=True)

        self.ok("Mundo eliminado.")

        if regenerate:
            self.info("Se generará un mundo nuevo al iniciar.")

        self.pause()

    # ------------------------------------------------------------------
    # Backups
    # ------------------------------------------------------------------

    def backups_menu(self):
        while True:
            self.screen_header("Backups")

            options = [
                ("1", "Crear backup", ""),
                ("2", "Listar backups", ""),
                ("3", "Restaurar backup", ""),
                ("0", "Volver", ""),
            ]

            choice = self.menu(options, title="Backups")

            if choice == "0":
                return
            elif choice == "1":
                self.create_backup(prefix="backup", interactive=True)
            elif choice == "2":
                self.list_backups()
                self.pause()
            elif choice == "3":
                self.restore_backup()

    def create_backup(self, prefix="backup", interactive=True):
        if not self.root.exists():
            self.error("No hay servidor instalado.")
            if interactive:
                self.pause()
            return None

        if interactive:
            self.screen_header("Crear backup")

            if self.is_running():
                if self.confirm("Servidor activo. ¿Detener antes de backup?", True):
                    self.stop_server(interactive=False)
                else:
                    self.warn("Backup con servidor activo puede ser inconsistente.")

        stamp = now_stamp()
        dest = self.backups_dir / f"{prefix}_{stamp}.tar.gz"

        def tar_filter(tarinfo):
            parts = Path(tarinfo.name).parts

            if "logs" in parts or "crash-reports" in parts:
                return None

            return tarinfo

        try:
            with console.status("Creando backup..."):
                with tarfile.open(dest, "w:gz") as tar:
                    tar.add(str(self.root), arcname=".", filter=tar_filter)

                with tarfile.open(dest, "r:gz") as tar:
                    tar.getnames()

            self.ok(f"Backup creado: {dest.name}")

        except Exception as error:
            self.error(f"Backup fallido: {error}")

            if dest.exists():
                dest.unlink()

            if interactive:
                self.pause()

            return None

        if interactive:
            self.pause()

        return dest

    def list_backups(self):
        self.screen_header("Backups")

        files = sorted(self.backups_dir.glob("*.tar.gz"), reverse=True)

        if not files:
            self.info("No hay backups.")
            return

        table = Table(box=box.SQUARE, header_style="cyan", title="Backups")
        table.add_column("Número", justify="right", style="bold")
        table.add_column("Archivo")
        table.add_column("Tamaño", justify="right")

        for index, file in enumerate(files, 1):
            size = file.stat().st_size // (1024 * 1024)
            table.add_row(str(index), file.name, f"{size} MB")

        console.print(table)

    def restore_backup(self):
        files = sorted(self.backups_dir.glob("*.tar.gz"), reverse=True)

        if not files:
            self.warn("No hay backups.")
            self.pause()
            return

        self.screen_header("Restaurar backup")

        table = Table(box=box.SQUARE, header_style="cyan", title="Backups")
        table.add_column("Número", justify="right", style="bold")
        table.add_column("Archivo")
        table.add_column("Tamaño", justify="right")

        for index, file in enumerate(files, 1):
            size = file.stat().st_size // (1024 * 1024)
            table.add_row(str(index), file.name, f"{size} MB")

        console.print(table)
        console.print("  0) Cancelar")

        choice = console.input("[cyan]Selecciona backup:[/cyan] ").strip()

        if choice == "0" or not choice.isdigit():
            return

        index = int(choice)

        if not (1 <= index <= len(files)):
            return

        backup = files[index - 1]

        if not self.confirm(f"¿Restaurar {backup.name}?", False):
            return

        if not self.confirm("Confirmación final. ¿Sí?", False):
            return

        if self.is_running():
            self.info("Deteniendo servidor...")
            self.stop_server(interactive=False)

        self.info("Creando backup previo...")
        pre_backup = self.create_backup(prefix="pre_restore", interactive=False)

        if pre_backup is None:
            if not self.confirm("No se pudo crear backup previo. ¿Continuar igualmente?", False):
                return

        try:
            with console.status("Restaurando..."):
                with tarfile.open(backup, "r:gz") as tar:
                    try:
                        tar.extractall(path=self.root, filter="data")
                    except TypeError:
                        tar.extractall(path=self.root)

            self.detect_server_jar()
            self.save_state()

            self.ok("Backup restaurado.")

        except Exception as error:
            self.error(f"Restauración fallida: {error}")

        self.pause()

    # ------------------------------------------------------------------
    # Logs
    # ------------------------------------------------------------------

    def logs_menu(self):
        while True:
            self.screen_header("Logs")

            options = [
                ("1", "Ver últimos logs", ""),
                ("2", "Ver errores", ""),
                ("3", "Ver crash reports", ""),
                ("0", "Volver", ""),
            ]

            choice = self.menu(options, title="Logs")

            if choice == "0":
                return
            elif choice == "1":
                self.show_latest_log()
            elif choice == "2":
                self.show_latest_log(errors_only=True)
            elif choice == "3":
                self.show_crash_reports()

    def read_log_lines(self, path, lines=80, errors_only=False):
        limit = lines * 5 if errors_only else lines

        if self.has_cmd("tail"):
            result = self.run(["tail", "-n", str(limit), str(path)], capture=True)
            text = getattr(result, "stdout", "") or ""
            all_lines = text.splitlines()
        else:
            all_lines = path.read_text(errors="ignore").splitlines()[-limit:]

        if errors_only:
            all_lines = [
                line for line in all_lines
                if any(key in line for key in ["ERROR", "Exception", "WARN", "Caused by"])
            ]

        return all_lines[-lines:]

    def print_log_line(self, line):
        escaped = esc(line)

        if "ERROR" in line or "Exception" in line or "Caused by" in line:
            console.print(f"[red]{escaped}[/red]")
        elif "WARN" in line:
            console.print(f"[yellow]{escaped}[/yellow]")
        elif "INFO" in line:
            console.print(f"[cyan]{escaped}[/cyan]")
        else:
            console.print(escaped)

    def show_latest_log(self, errors_only=False):
        latest = self.logs_dir / "latest.log"

        self.screen_header("latest.log")

        if not latest.exists():
            self.warn("No existe latest.log.")
            self.pause()
            return

        lines = self.read_log_lines(latest, lines=80, errors_only=errors_only)

        for line in lines:
            self.print_log_line(line)

        console.print()
        self.pause()

    def show_crash_reports(self):
        crash_dir = self.root / "crash-reports"

        self.screen_header("Crash reports")

        if not crash_dir.exists():
            self.info("No hay crash reports.")
            self.pause()
            return

        files = sorted(crash_dir.glob("crash-*.txt"), reverse=True)

        if not files:
            self.info("No hay crash reports.")
            self.pause()
            return

        table = Table(box=box.SQUARE, header_style="cyan", title="Crash reports")
        table.add_column("Número", justify="right", style="bold")
        table.add_column("Archivo")

        for index, file in enumerate(files[:10], 1):
            table.add_row(str(index), file.name)

        console.print(table)
        console.print("  0) Volver")

        choice = console.input("[cyan]Opción:[/cyan] ").strip()

        if choice == "0" or not choice.isdigit():
            return

        index = int(choice)

        if 1 <= index <= len(files):
            self.screen_header(files[index - 1].name)
            content = esc(files[index - 1].read_text(errors="ignore")[:8000])
            console.print(Panel(content, border_style="red"))
            self.pause()

    # ------------------------------------------------------------------
    # Red y playit.gg
    # ------------------------------------------------------------------

    def playit_command(self):
        if self.has_cmd("playit"):
            return "playit"

        if self.has_cmd("playitd"):
            return "playitd"

        return None

    def network_menu(self):
        while True:
            self.screen_header("Red y playit.gg")

            options = [
                ("1", "Estado de red", ""),
                ("2", "Instalar playit.gg", ""),
                ("3", "Iniciar playit.gg", ""),
                ("4", "Detener playit.gg", ""),
                ("5", "Ver claim / panel", ""),
                ("6", "Comprobar puerto", ""),
                ("0", "Volver", ""),
            ]

            choice = self.menu(options, title="Red")

            if choice == "0":
                return
            elif choice == "1":
                self.network_status()
                self.pause()
            elif choice == "2":
                self.install_playit()
                self.pause()
            elif choice == "3":
                self.start_playit()
                self.pause()
            elif choice == "4":
                self.stop_playit()
                self.pause()
            elif choice == "5":
                self.playit_claim()
            elif choice == "6":
                self.check_port()
                self.pause()

    def network_status(self):
        self.screen_header("Estado de red")

        table = Table(show_header=False, box=box.SQUARE)
        table.add_column(style="dim")
        table.add_column()

        table.add_row("IP local", self.local_ip())
        table.add_row("Puerto", str(self.state.get("port", "?")))
        table.add_row("Servidor", "Activo" if self.is_running() else "Detenido")
        table.add_row("Playit", "Activo" if self.playit_running() else "Inactivo")
        table.add_row("Binario playit", self.playit_command() or "No instalado")

        console.print(table)

    def install_playit(self):
        command = self.playit_command()

        if command:
            self.ok(f"playit ya instalado: {command}")
            self.state["playit_installed"] = True
            self.save_state()
            return True

        if not self.has_cmd("pkg"):
            self.error("No se encontró pkg para instalar playit.")
            return False

        with console.status("Añadiendo repositorio TUR..."):
            self.run(["pkg", "install", "-y", "tur-repo"], capture=True)
            self.run(["pkg", "update", "-y"], capture=True)

        for package in ["playit", "playitd"]:
            with console.status(f"Instalando {package}..."):
                self.run(["pkg", "install", "-y", package], capture=True)

            command = self.playit_command()

            if command:
                self.ok(f"playit instalado: {command}")
                self.state["playit_installed"] = True
                self.save_state()
                return True

        self.error("No se pudo instalar playit.")
        return False

    def start_playit(self):
        command = self.playit_command()

        if not command:
            if self.confirm("playit no instalado. ¿Instalar ahora?", True):
                if not self.install_playit():
                    return

                command = self.playit_command()
            else:
                return

        if self.playit_running():
            self.warn("playit ya está activo.")
            return

        self.run(["tmux", "kill-session", "-t", self.TMUX_PLAYIT], capture=True)
        self.run(["tmux", "new-session", "-d", "-s", self.TMUX_PLAYIT, "bash", "-c", command])

        self.ok("playit iniciado en tmux.")

    def stop_playit(self):
        if not self.playit_running():
            self.warn("playit no está activo.")
            return

        self.run(["tmux", "kill-session", "-t", self.TMUX_PLAYIT], capture=True)
        self.ok("playit detenido.")

    def playit_claim(self):
        if not self.playit_running():
            self.warn("playit no está activo.")
            self.pause()
            return

        if self.has_cmd("playit-cli"):
            self.run(["playit-cli"])
            self.pause()
            return

        self.info("Abre https://playit.gg y reclama el agente desde la consola de playit.")

        if self.confirm("¿Abrir sesión tmux de playit para ver el claim?", True):
            self.run(["tmux", "attach", "-t", self.TMUX_PLAYIT])

    def check_port(self):
        port = safe_int(self.state.get("port", 25565), 25565)

        try:
            sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            sock.settimeout(1)
            result = sock.connect_ex(("127.0.0.1", port))
            sock.close()
        except Exception as error:
            self.error(str(error))
            return

        if result == 0:
            self.ok(f"Puerto {port} está escuchando en local.")
        else:
            self.warn(f"Puerto {port} no está escuchando en local.")

        self.info(f"IP local: {self.local_ip()}")
        self.info("Para acceso externo usa playit.gg o port forwarding.")

    # ------------------------------------------------------------------
    # Herramientas
    # ------------------------------------------------------------------

    def tools_menu(self):
        while True:
            self.screen_header("Herramientas")

            options = [
                ("1", "Diagnóstico", ""),
                ("2", "Cambiar RAM", ""),
                ("3", "Watchdog ON/OFF", ""),
                ("4", "Cambiar canal del pack", ""),
                ("5", "Desinstalar servidor", ""),
                ("0", "Volver", ""),
            ]

            choice = self.menu(options, title="Herramientas")

            if choice == "0":
                return
            elif choice == "1":
                self.diagnostics()
            elif choice == "2":
                self.change_ram()
            elif choice == "3":
                self.toggle_watchdog()
            elif choice == "4":
                self.change_pack_channels()
            elif choice == "5":
                self.uninstall_server()

    def diagnostics(self):
        self.screen_header("Diagnóstico")

        checks = [
            ("python", self.has_cmd("python") or self.has_cmd("python3")),
            ("java", self.has_cmd("java")),
            ("tmux", self.has_cmd("tmux")),
            ("tar", self.has_cmd("tar")),
            ("pgrep", self.has_cmd("pgrep")),
            ("playit", self.playit_command() is not None),
        ]

        table = Table(box=box.SQUARE, header_style="cyan", title="Diagnóstico")
        table.add_column("Componente")
        table.add_column("Estado")

        for name, available in checks:
            table.add_row(name, "[green]Disponible[/green]" if available else "[red]Falta[/red]")

        table.add_row("Servidor instalado", "[green]Sí[/green]" if self.is_installed() else "[red]No[/red]")
        table.add_row("Servidor activo", "[green]Sí[/green]" if self.is_running() else "[red]No[/red]")
        table.add_row("Archivo de arranque", str(self.state.get("server_jar", "?")))
        table.add_row("Contenido instalado", str(self.content_count()))
        table.add_row("Carpeta de contenido", str(self.content_dir()))
        table.add_row("RAM total", f"{self.total_ram_mb()} MB")
        table.add_row("Disco libre", f"{self.disk_free_gb()} GB")
        table.add_row("Carpeta", str(self.root))

        console.print(table)

        if self.has_cmd("java"):
            result = self.run(["java", "-version"], capture=True)
            stderr = getattr(result, "stderr", "") or ""

            if stderr:
                console.print(Panel(esc(stderr.strip()), title="Java", border_style="cyan"))

        self.pause()

    def change_ram(self):
        ram_min, ram_max, tag = self.auto_ram()

        self.screen_header("RAM")

        table = Table(show_header=False, box=box.SQUARE)
        table.add_column(style="dim")
        table.add_column()
        table.add_row("RAM detectada", f"{self.total_ram_mb()} MB ({tag})")
        table.add_row("Actual", f"{self.state.get('ram_min','?')} / {self.state.get('ram_max','?')}")
        table.add_row("Recomendado", f"{ram_min} / {ram_max}")

        console.print(table)

        if self.confirm("¿Usar recomendado?", True):
            self.state["ram_min"] = ram_min
            self.state["ram_max"] = ram_max
        else:
            self.state["ram_min"] = self.ask_text("RAM mínima", self.state.get("ram_min", ram_min))
            self.state["ram_max"] = self.ask_text("RAM máxima", self.state.get("ram_max", ram_max))

        self.save_state()
        self.ok("RAM actualizada.")
        self.pause()

    def toggle_watchdog(self):
        self.state["watchdog"] = not self.state.get("watchdog", False)
        self.save_state()
        self.ok(f"Watchdog por defecto: {'ON' if self.state['watchdog'] else 'OFF'}")
        self.pause()

    def uninstall_server(self):
        self.screen_header("Desinstalar servidor")

        if not self.confirm("¿Desinstalar servidor?", False):
            return

        if not self.confirm("Confirmación final. Se moverá la carpeta a papelera. ¿Sí?", False):
            return

        if self.is_running():
            self.stop_server(interactive=False)

        if self.scheduler_running():
            self.run(["tmux", "kill-session", "-t", self.TMUX_SCHEDULER], capture=True)

        if self.root.exists():
            dest = self.trash_dir / f"root_{now_stamp()}"
            shutil.move(str(self.root), str(dest))

        self.state["installed"] = False
        self.save_state()

        self.ok("Servidor desinstalado.")
        self.pause()

    # ------------------------------------------------------------------
    # Scheduler
    # ------------------------------------------------------------------

    def load_jobs(self):
        if self.jobs_file.exists():
            try:
                return json.loads(self.jobs_file.read_text())
            except Exception:
                return []

        return []

    def save_jobs(self, jobs):
        self.jobs_file.write_text(json.dumps(jobs, indent=2, ensure_ascii=False))

    def scheduler_menu(self):
        while True:
            self.screen_header("Tareas programadas")

            options = [
                ("1", "Estado scheduler", ""),
                ("2", "Iniciar scheduler", ""),
                ("3", "Detener scheduler", ""),
                ("4", "Añadir backup programado", ""),
                ("5", "Añadir reinicio programado", ""),
                ("6", "Añadir comando programado", ""),
                ("7", "Ver / borrar trabajos", ""),
                ("0", "Volver", ""),
            ]

            choice = self.menu(options, title="Scheduler")

            if choice == "0":
                return
            elif choice == "1":
                self.scheduler_status()
                self.pause()
            elif choice == "2":
                self.start_scheduler()
                self.pause()
            elif choice == "3":
                self.stop_scheduler()
                self.pause()
            elif choice == "4":
                self.add_job("backup")
            elif choice == "5":
                self.add_job("restart")
            elif choice == "6":
                self.add_job("command")
            elif choice == "7":
                self.manage_jobs()

    def scheduler_status(self):
        self.screen_header("Estado scheduler")

        table = Table(show_header=False, box=box.SQUARE)
        table.add_column(style="dim")
        table.add_column()
        table.add_row("Scheduler", "Activo" if self.scheduler_running() else "Inactivo")
        table.add_row("Trabajos", str(len(self.load_jobs())))

        console.print(table)

    def add_job(self, job_type):
        jobs = self.load_jobs()

        interval = self.ask_int("Intervalo en minutos", 60)

        job = {
            "id": now_stamp(),
            "type": job_type,
            "interval_minutes": interval,
            "enabled": True,
            "last_run": 0,
        }

        if job_type == "command":
            job["command"] = self.ask_text("Comando", "say Backup automático")

        jobs.append(job)
        self.save_jobs(jobs)

        self.ok("Trabajo añadido.")
        self.pause()

    def manage_jobs(self):
        while True:
            jobs = self.load_jobs()
            self.screen_header("Trabajos")

            if not jobs:
                self.info("No hay trabajos.")
                self.pause()
                return

            table = Table(box=box.SQUARE, header_style="cyan", title="Trabajos")
            table.add_column("Número", justify="right", style="bold")
            table.add_column("Tipo")
            table.add_column("Intervalo")
            table.add_column("Activo")
            table.add_column("Comando")

            for index, job in enumerate(jobs, 1):
                table.add_row(
                    str(index),
                    job.get("type", "?"),
                    f"{job.get('interval_minutes', 0)} min",
                    "Sí" if job.get("enabled") else "No",
                    job.get("command", ""),
                )

            console.print(table)

            options = [
                ("1", "Borrar trabajo", ""),
                ("2", "Activar/desactivar", ""),
                ("0", "Volver", ""),
            ]

            choice = self.menu(options, title="Acciones")

            if choice == "0":
                return

            if choice not in ("1", "2"):
                continue

            index = self.ask_int("Número de trabajo", 0)

            if index < 1 or index > len(jobs):
                continue

            if choice == "1":
                if self.confirm("¿Borrar trabajo?", False):
                    jobs.pop(index - 1)
                    self.save_jobs(jobs)
                    self.ok("Trabajo borrado.")
                    self.pause()

            elif choice == "2":
                jobs[index - 1]["enabled"] = not jobs[index - 1].get("enabled", True)
                self.save_jobs(jobs)
                self.ok("Trabajo actualizado.")
                self.pause()

    def start_scheduler(self):
        if self.scheduler_running():
            self.warn("Scheduler ya activo.")
            return

        jobs = self.load_jobs()

        if not jobs:
            self.warn("No hay trabajos programados.")
            return

        script = Path(__file__).resolve()
        command = f"{shlex.quote(sys.executable)} {shlex.quote(str(script))} --scheduler-daemon"

        self.run(["tmux", "kill-session", "-t", self.TMUX_SCHEDULER], capture=True)
        self.run(["tmux", "new-session", "-d", "-s", self.TMUX_SCHEDULER, "bash", "-c", command])

        self.ok("Scheduler iniciado.")

    def stop_scheduler(self):
        if not self.scheduler_running():
            self.warn("Scheduler no activo.")
            return

        self.run(["tmux", "kill-session", "-t", self.TMUX_SCHEDULER], capture=True)
        self.ok("Scheduler detenido.")

    def run_scheduler_daemon(self):
        while True:
            try:
                self.run_due_jobs()
            except Exception:
                pass

            time.sleep(30)

    def run_due_jobs(self):
        jobs = self.load_jobs()
        now = time.time()
        changed = False

        for job in jobs:
            if not job.get("enabled", True):
                continue

            interval = safe_int(job.get("interval_minutes", 0), 0) * 60

            if interval <= 0:
                continue

            last = safe_int(job.get("last_run", 0), 0)

            if now - last >= interval:
                job_type = job.get("type")

                if job_type == "backup":
                    if self.is_running():
                        self.send_server_command("save-all")
                        time.sleep(3)

                    self.create_backup(prefix="scheduled", interactive=False)

                elif job_type == "restart":
                    self.restart_server(interactive=False)

                elif job_type == "command":
                    self.send_server_command(job.get("command", "say Programado"))

                job["last_run"] = now
                changed = True

        if changed:
            self.save_jobs(jobs)

    # ------------------------------------------------------------------
    # Modrinth
    # ------------------------------------------------------------------

    def modrinth_search(self, query, project_type="mod", limit=10):
        def fetch(facets):
            encoded_query = urllib.parse.quote(query)
            encoded_facets = urllib.parse.quote(json.dumps(facets))
            url = f"https://api.modrinth.com/v2/search?query={encoded_query}&facets={encoded_facets}&limit={limit}"
            data = self.api_get(url)
            return data.get("hits", [])

        facets = [[f"project_type:{project_type}"]]

        if project_type == "plugin":
            facets.append(["categories:paper", "categories:spigot", "categories:bukkit"])

        hits = fetch(facets)

        if not hits and project_type == "plugin":
            hits = fetch([["project_type:plugin"]])

        return hits

    def get_best_version(self, project_id, mc_version, loader=None, channels=None):
        if channels is None:
            channels = self.state.get("pack_channels", ["release", "beta"])

        targets = [mc_version]

        if str(mc_version).count(".") == 2:
            targets.append(".".join(str(mc_version).split(".")[:2]))

        alpha_candidate = None

        for game_version in targets:
            encoded_versions = urllib.parse.quote(json.dumps([game_version]))

            base_url = (
                f"https://api.modrinth.com/v2/project/{urllib.parse.quote(project_id)}/version"
                f"?game_versions={encoded_versions}"
            )

            if loader:
                encoded_loaders = urllib.parse.quote(json.dumps([loader]))
                url = f"{base_url}&loaders={encoded_loaders}"
            else:
                url = base_url

            try:
                data = self.api_get(url)
            except urllib.error.HTTPError:
                continue
            except Exception:
                continue

            allowed = [item for item in ["release", "beta", "alpha"] if item in channels]

            for version_type in allowed:
                candidates = [item for item in data if item.get("version_type") == version_type]

                if candidates:
                    return self.modrinth_version_info(candidates[0], game_version, project_id)

            if "alpha" not in channels:
                alphas = [item for item in data if item.get("version_type") == "alpha"]

                if alphas and alpha_candidate is None:
                    alpha_candidate = (alphas[0], game_version)

        if alpha_candidate:
            return self.modrinth_version_info(alpha_candidate[0], alpha_candidate[1], project_id)

        return None

    def modrinth_version_info(self, version_obj, game_version, project_id):
        files = version_obj.get("files", [])

        if not files:
            return None

        primary = next((file for file in files if file.get("primary")), files[0])

        return {
            "project_id": version_obj.get("project_id", project_id),
            "version": version_obj.get("version_number", "?"),
            "version_type": version_obj.get("version_type", "?"),
            "game_version": game_version,
            "url": primary.get("url"),
            "filename": primary.get("filename"),
            "sha256": (primary.get("hashes") or {}).get("sha256"),
            "dependencies": version_obj.get("dependencies", []),
        }

    # ------------------------------------------------------------------
    # Mods / Plugins
    # ------------------------------------------------------------------

    def mods_menu(self):
        while True:
            self.screen_header("Mods/Plugins")

            options = [
                ("1", "Listar instalados", ""),
                ("2", "Buscar en Modrinth", ""),
                ("3", "Pack de optimización Fabric", ""),
                ("4", "Estado del pack", ""),
                ("5", "Reintentar mods fallidos", ""),
                ("6", "Borrar mod/plugin", ""),
                ("0", "Volver", ""),
            ]

            choice = self.menu(options, title="Mods/Plugins")

            if choice == "0":
                return
            elif choice == "1":
                self.list_mods()
                self.pause()
            elif choice == "2":
                self.install_mod_search()
            elif choice == "3":
                self.pack_menu()
            elif choice == "4":
                self.pack_status()
                self.pause()
            elif choice == "5":
                self.pack_retry_failed()
            elif choice == "6":
                self.remove_mod()

    def list_mods(self):
        directory = self.content_dir()

        title = "Plugins instalados" if self.state.get("loader") == "paper" else "Mods instalados"

        self.screen_header(title)

        if not directory.exists():
            self.info(f"No hay carpeta {directory.name}.")
            return

        jars = sorted(directory.glob("*.jar"))

        if not jars:
            self.info("No hay archivos instalados.")
            return

        meta = self.load_mods_meta()
        meta_by_file = {
            item.get("filename"): item
            for item in meta.values()
            if item.get("filename")
        }

        table = Table(box=box.SQUARE, header_style="cyan", title=title)
        table.add_column("Número", justify="right", style="bold")
        table.add_column("Archivo")
        table.add_column("Versión")
        table.add_column("Tamaño", justify="right")

        for index, jar in enumerate(jars, 1):
            size = jar.stat().st_size // 1024
            version = meta_by_file.get(jar.name, {}).get("version", "")
            table.add_row(str(index), jar.name, version, f"{size} KB")

        console.print(table)

    def remove_mod(self):
        directory = self.content_dir()

        if not directory.exists():
            self.warn(f"No hay carpeta {directory.name}.")
            self.pause()
            return

        jars = sorted(directory.glob("*.jar"))

        if not jars:
            self.warn("No hay archivos.")
            self.pause()
            return

        self.screen_header("Borrar mod/plugin")

        table = Table(box=box.SQUARE, header_style="cyan", title="Archivos")
        table.add_column("Número", justify="right", style="bold")
        table.add_column("Archivo")

        for index, jar in enumerate(jars, 1):
            table.add_row(str(index), jar.name)

        console.print(table)
        console.print("  0) Cancelar")

        choice = console.input("[cyan]Selecciona archivo:[/cyan] ").strip()

        if choice == "0" or not choice.isdigit():
            return

        index = int(choice)

        if 1 <= index <= len(jars):
            jar = jars[index - 1]

            if self.confirm(f"¿Borrar {jar.name}?", False):
                self.trash_path(jar)

                meta = self.load_mods_meta()
                changed = False

                for project_id in list(meta.keys()):
                    if meta[project_id].get("filename") == jar.name:
                        del meta[project_id]
                        changed = True

                if changed:
                    self.mods_meta_file.write_text(json.dumps(meta, indent=2, ensure_ascii=False))

                self.ok("Archivo movido a papelera.")
                self.pause()

    def install_mod_search(self):
        if not self.is_installed():
            self.warn("Servidor no instalado.")
            self.pause()
            return

        loader = self.state.get("loader")

        if loader not in ("fabric", "paper", "forge", "neoforge"):
            self.warn("Loader no soportado para búsqueda.")
            self.pause()
            return

        query = self.ask_text("Buscar", "")

        if not query:
            return

        project_type = "plugin" if loader == "paper" else "mod"
        version_loader = None if loader == "paper" else loader

        try:
            hits = self.modrinth_search(query, project_type=project_type, limit=10)
        except Exception as error:
            self.error(str(error))
            self.pause()
            return

        if not hits:
            self.warn("Sin resultados.")
            self.pause()
            return

        self.screen_header("Resultados")

        table = Table(box=box.SQUARE, header_style="cyan", title="Resultados")
        table.add_column("Número", justify="right", style="bold")
        table.add_column("Nombre")
        table.add_column("Descripción")

        for index, hit in enumerate(hits, 1):
            table.add_row(
                str(index),
                hit.get("title", "?"),
                (hit.get("description", "") or "")[:60],
            )

        console.print(table)
        console.print("  0) Cancelar")

        choice = console.input("[cyan]Opción:[/cyan] ").strip()

        if choice == "0" or not choice.isdigit():
            return

        index = int(choice)

        if not (1 <= index <= len(hits)):
            return

        project_id = hits[index - 1].get("project_id")

        if not project_id:
            self.error("Proyecto inválido.")
            self.pause()
            return

        if self.is_running():
            if self.confirm("Servidor activo. ¿Detener antes de instalar?", True):
                self.stop_server(interactive=False)
            else:
                self.warn("Instalar con servidor activo puede requerir reinicio.")

        channels = self.state.get("pack_channels", ["release", "beta"])

        info = self.get_best_version(
            project_id,
            self.state.get("minecraft_version", ""),
            loader=version_loader,
            channels=channels,
        )

        if not info:
            self.error("No se encontró versión compatible.")
            self.pause()
            return

        if info["version_type"] == "alpha" and "alpha" not in channels:
            if not self.confirm(f"{info['filename']} es alpha. ¿Instalar?", False):
                self.warn("Instalación omitida.")
                self.pause()
                return

        required = [
            dependency for dependency in info.get("dependencies", [])
            if dependency.get("dependency_type") == "required"
        ]

        if required:
            self.warn(f"Este archivo tiene {len(required)} dependencias requeridas. Revisa que estén instaladas.")

        directory = self.content_dir()
        directory.mkdir(parents=True, exist_ok=True)

        result = self.download_url(
            info["url"],
            directory / info["filename"],
            info.get("sha256"),
        )

        if result:
            self.save_mod_meta(info)
            self.ok(f"Archivo instalado: {info['filename']}")
        else:
            self.error("No se pudo instalar el archivo.")

        self.pause()

    def load_mods_meta(self):
        if self.mods_meta_file.exists():
            try:
                return json.loads(self.mods_meta_file.read_text())
            except Exception:
                return {}

        return {}

    def save_mod_meta(self, info):
        meta = self.load_mods_meta()

        meta[info["project_id"]] = {
            "project_id": info["project_id"],
            "version": info["version"],
            "version_type": info["version_type"],
            "filename": info["filename"],
            "game_version": info["game_version"],
            "installed_at": now_stamp(),
        }

        self.mods_meta_file.write_text(json.dumps(meta, indent=2, ensure_ascii=False))

    # ------------------------------------------------------------------
    # Pack de optimización
    # ------------------------------------------------------------------

    def optimization_pack(self):
        return [
            {"slug": "fabric-api", "name": "Fabric API", "search": "Fabric API", "type": "library", "risk": "low"},
            {"slug": "fabric-language-kotlin", "name": "Fabric Language Kotlin", "search": "Fabric Language Kotlin", "type": "library", "risk": "low"},
            {"slug": "cloth-config", "name": "Cloth Config", "search": "Cloth Config API", "type": "library", "risk": "low"},
            {"slug": "architectury-api", "name": "Architectury API", "search": "Architectury API", "type": "library", "risk": "low"},
            {"slug": "resourceful-lib", "name": "Resourceful Lib", "search": "Resourceful Lib", "type": "library", "risk": "low"},
            {"slug": "resourceful-config", "name": "Resourceful Config", "search": "Resourceful Config", "type": "library", "risk": "low"},
            {"slug": "collective", "name": "Collective", "search": "Collective", "type": "library", "risk": "low"},
            {"slug": "forge-config-api-port", "name": "Forge Config API Port", "search": "Forge Config API Port", "type": "library", "risk": "low"},
            {"slug": "lithium", "name": "Lithium", "search": "Lithium", "type": "optimization", "risk": "low"},
            {"slug": "ferrite-core", "name": "FerriteCore", "search": "FerriteCore", "type": "optimization", "risk": "low"},
            {"slug": "modernfix", "name": "ModernFix", "search": "ModernFix", "type": "optimization", "risk": "medium"},
            {"slug": "clumps", "name": "Clumps", "search": "Clumps", "type": "optimization", "risk": "low"},
            {"slug": "achievement-optimizer", "name": "AchievementOptimizer", "search": "AchievementOptimizer", "type": "optimization", "risk": "low"},
            {"slug": "noisium", "name": "Noisium/Noisiumed", "search": "Noisiumed", "type": "optimization", "risk": "medium"},
            {"slug": "structure-layout-optimizer", "name": "Structure Layout Optimizer", "search": "Structure Layout Optimizer", "type": "optimization", "risk": "medium"},
            {"slug": "chunky", "name": "Chunky", "search": "Chunky", "type": "pregeneration", "risk": "low"},
            {"slug": "immersive-optimization", "name": "Immersive Optimization", "search": "Immersive Optimization", "type": "optimization", "risk": "medium"},
            {"slug": "alternate-current", "name": "Alternate Current", "search": "Alternate Current", "type": "optimization", "risk": "medium", "behavior": "Cambia redstone"},
            {"slug": "ksyxis", "name": "Ksyxis", "search": "Ksyxis", "type": "optimization", "risk": "medium", "behavior": "Spawn chunks"},
            {"slug": "scalablelux", "name": "ScalableLux", "search": "ScalableLux", "type": "optimization", "risk": "high", "behavior": "Iluminación experimental"},
            {"slug": "toofast", "name": "TooFast", "search": "TooFast", "type": "optimization", "risk": "medium"},
        ]

    def pack_menu(self):
        while True:
            pack_state = self.load_pack_state()
            mods = pack_state.get("mods", {})
            installed = sum(1 for item in mods.values() if item.get("status") == "installed")
            failed = sum(1 for item in mods.values() if item.get("status") == "failed")
            total = len(self.optimization_pack())

            self.screen_header("Pack de optimización Fabric")

            table = Table(show_header=False, box=box.SQUARE)
            table.add_column(style="dim")
            table.add_column()
            table.add_row("Estado", f"{installed}/{total} instalados")
            table.add_row("Fallidos", str(failed))
            table.add_row("Canal", ", ".join(self.state.get("pack_channels", ["release", "beta"])))

            console.print(table)

            options = [
                ("1", "Instalar uno por uno", ""),
                ("2", "Instalar recomendado con avisos", ""),
                ("3", "Simular instalación", ""),
                ("4", "Reintentar fallidos", ""),
                ("5", "Ver estado del pack", ""),
                ("6", "Cambiar canal", ""),
                ("0", "Volver", ""),
            ]

            choice = self.menu(options, title="Pack")

            if choice == "0":
                return
            elif choice == "1":
                self.pack_execute(mode="one")
            elif choice == "2":
                self.pack_execute(mode="auto")
            elif choice == "3":
                self.pack_execute(mode="simulate")
            elif choice == "4":
                self.pack_retry_failed()
            elif choice == "5":
                self.pack_status()
                self.pause()
            elif choice == "6":
                self.change_pack_channels()

    def change_pack_channels(self):
        self.screen_header("Canal de versiones")

        options = [
            ("1", "Solo estable", ""),
            ("2", "Estable + beta", ""),
            ("3", "Estable + beta + alpha", ""),
            ("0", "Volver", ""),
        ]

        choice = self.menu(options, title="Canal")

        if choice == "1":
            self.state["pack_channels"] = ["release"]
        elif choice == "2":
            self.state["pack_channels"] = ["release", "beta"]
        elif choice == "3":
            self.state["pack_channels"] = ["release", "beta", "alpha"]
        elif choice == "0":
            return

        self.save_state()
        self.ok("Canal actualizado.")
        self.pause()

    def load_pack_state(self):
        if self.pack_state_file.exists():
            try:
                return json.loads(self.pack_state_file.read_text())
            except Exception:
                return {"mods": {}}

        return {"mods": {}}

    def save_pack_state(self, state):
        self.pack_state_file.write_text(json.dumps(state, indent=2, ensure_ascii=False))

    def pack_execute(self, mode):
        if self.state.get("loader") != "fabric":
            self.warn("Este pack está pensado para Fabric.")
            self.pause()
            return

        if not self.is_installed():
            self.warn("Servidor no instalado.")
            self.pause()
            return

        if mode != "simulate" and self.is_running():
            if self.confirm("Servidor activo. ¿Detener antes de instalar pack?", True):
                self.stop_server(interactive=False)
            else:
                self.warn("No se instalará el pack con servidor activo.")
                self.pause()
                return

        if mode != "simulate" and self.confirm("¿Crear backup antes del pack?", True):
            self.create_backup(prefix="pre_pack", interactive=False)

        pack_state = self.load_pack_state()
        catalog = self.optimization_pack()
        total = len(catalog)

        summary = {
            "installed": [],
            "failed": [],
            "skipped": [],
            "simulated": [],
            "cancel": False,
        }

        channels = self.state.get("pack_channels", ["release", "beta"])

        for index, mod in enumerate(catalog, 1):
            existing = pack_state["mods"].get(mod["slug"], {})

            if mode == "auto" and existing.get("status") == "installed":
                self.ok(f"{mod['name']} ya instalado. Saltando.")
                continue

            if mode == "one" and existing.get("status") == "installed":
                self.screen_header(f"Pack | Mod {index}/{total}")
                self.info(f"{mod['name']} ya instalado.")
                self.info(f"Versión: {existing.get('version','?')}")

                choice = self.menu(
                    [
                        ("1", "Reinstalar/actualizar", ""),
                        ("2", "Saltar", ""),
                        ("0", "Cancelar pack", ""),
                    ],
                    title=mod["name"],
                )

                if choice == "0":
                    summary["cancel"] = True
                    break

                if choice != "1":
                    summary["skipped"].append(mod["name"])
                    continue

            self.pack_process_mod(mod, index, total, mode, pack_state, summary, channels)

            if summary["cancel"]:
                break

            if mode != "simulate":
                self.save_pack_state(pack_state)

        self.pack_summary(summary)

    def pack_process_mod(self, mod, index, total, mode, pack_state, summary, channels):
        self.screen_header(f"Pack | Mod {index}/{total}")

        table = Table(show_header=False, box=box.SQUARE)
        table.add_column(style="dim")
        table.add_column()
        table.add_row("Mod", mod["name"])
        table.add_row("Tipo", mod.get("type", "mod"))
        table.add_row("Riesgo", mod.get("risk", "?"))

        if mod.get("behavior"):
            table.add_row("Nota", mod["behavior"])

        console.print(table)

        try:
            info = self.resolve_pack_mod(mod, channels)
        except Exception as error:
            info = None
            self.error(str(error))

        if not info:
            self.error(f"No se encontró versión compatible para {mod['name']}.")

            pack_state["mods"][mod["slug"]] = {
                "status": "failed",
                "error": "not_found",
                "name": mod["name"],
            }

            summary["failed"].append(mod["name"])

            if mode == "one":
                self.pause()

            return

        info_table = Table(show_header=False, box=box.SQUARE)
        info_table.add_column(style="dim")
        info_table.add_column()
        info_table.add_row("Versión", info["version"])
        info_table.add_row("Tipo", info["version_type"])
        info_table.add_row("Juego", info["game_version"])
        info_table.add_row("Archivo", info["filename"])

        console.print(info_table)

        required = [
            dependency for dependency in info.get("dependencies", [])
            if dependency.get("dependency_type") == "required"
        ]

        if required:
            console.print(f"[yellow]Dependencias requeridas: {len(required)}[/yellow]")

        if info["version_type"] == "alpha" and "alpha" not in channels:
            self.warn("Esta versión es alpha y puede ser inestable.")

            if not self.confirm("¿Instalar alpha?", False):
                pack_state["mods"][mod["slug"]] = {
                    "status": "skipped",
                    "name": mod["name"],
                    "reason": "alpha",
                }

                summary["skipped"].append(mod["name"])

                if mode == "one":
                    self.pause()

                return

        if mode == "simulate":
            summary["simulated"].append(f"{mod['name']} -> {info['filename']}")
            return

        if mode == "one":
            choice = self.menu(
                [
                    ("1", "Instalar", ""),
                    ("2", "Saltar", ""),
                    ("0", "Cancelar pack", ""),
                ],
                title=mod["name"],
            )

            if choice == "0":
                summary["cancel"] = True
                return

            if choice != "1":
                pack_state["mods"][mod["slug"]] = {
                    "status": "skipped",
                    "name": mod["name"],
                }

                summary["skipped"].append(mod["name"])
                return

        mods_dir = self.root / "mods"
        mods_dir.mkdir(parents=True, exist_ok=True)

        old_meta = self.load_mods_meta().get(info["project_id"], {})
        old_file = old_meta.get("filename")

        result = self.download_url(
            info["url"],
            mods_dir / info["filename"],
            info.get("sha256"),
        )

        if result:
            if old_file and old_file != info["filename"]:
                old_path = mods_dir / old_file

                if old_path.exists():
                    old_path.unlink()

            self.save_mod_meta(info)

            pack_state["mods"][mod["slug"]] = {
                "status": "installed",
                "name": mod["name"],
                "version": info["version"],
                "filename": info["filename"],
                "version_type": info["version_type"],
                "game_version": info["game_version"],
            }

            summary["installed"].append(mod["name"])
            self.ok(f"{mod['name']} instalado.")
        else:
            pack_state["mods"][mod["slug"]] = {
                "status": "failed",
                "name": mod["name"],
                "error": "download_failed",
            }

            summary["failed"].append(mod["name"])
            self.error(f"{mod['name']} no se instaló.")

        if mode == "one":
            self.pause()

    def resolve_pack_mod(self, mod, channels):
        loader = "fabric"
        mc = self.state.get("minecraft_version", "")

        try:
            info = self.get_best_version(mod["slug"], mc, loader=loader, channels=channels)

            if info:
                return info
        except Exception:
            pass

        try:
            hits = self.modrinth_search(mod.get("search", mod["name"]), project_type="mod", limit=3)

            if hits:
                project_id = hits[0].get("project_id")

                if project_id:
                    return self.get_best_version(project_id, mc, loader=loader, channels=channels)
        except Exception:
            pass

        return None

    def pack_retry_failed(self):
        pack_state = self.load_pack_state()
        mods = pack_state.get("mods", {})
        failed = [slug for slug, item in mods.items() if item.get("status") == "failed"]

        if not failed:
            self.ok("No hay mods fallidos.")
            self.pause()
            return

        catalog = {item["slug"]: item for item in self.optimization_pack()}
        channels = self.state.get("pack_channels", ["release", "beta"])

        summary = {
            "installed": [],
            "failed": [],
            "skipped": [],
            "simulated": [],
            "cancel": False,
        }

        if self.is_running():
            if self.confirm("Servidor activo. ¿Detener antes de reintentar?", True):
                self.stop_server(interactive=False)
            else:
                return

        for index, slug in enumerate(failed, 1):
            mod = catalog.get(slug)

            if not mod:
                continue

            self.pack_process_mod(mod, index, len(failed), "auto", pack_state, summary, channels)
            self.save_pack_state(pack_state)

        self.pack_summary(summary)

    def pack_summary(self, summary):
        self.screen_header("Resumen del pack")

        if summary["cancel"]:
            self.warn("Instalación cancelada por el usuario.")

        if summary["simulated"]:
            table = Table(box=box.SQUARE, header_style="cyan", title="Simulación")
            table.add_column("Resultado")

            for item in summary["simulated"]:
                table.add_row(item)

            console.print(table)

        table = Table(box=box.SQUARE, header_style="cyan", title="Resultado")
        table.add_column("Estado")
        table.add_column("Mod")

        for item in summary["installed"]:
            table.add_row("[green]Instalado[/green]", item)

        for item in summary["skipped"]:
            table.add_row("[yellow]Saltado[/yellow]", item)

        for item in summary["failed"]:
            table.add_row("[red]Fallido[/red]", item)

        console.print(table)

        if summary["failed"]:
            self.warn(f"{len(summary['failed'])} mods no se instalaron.")
            self.warn("El servidor puede funcionar, pero faltan optimizaciones.")
        else:
            self.ok("Pack completado.")

        self.pause()

    def pack_status(self):
        pack_state = self.load_pack_state()
        mods = pack_state.get("mods", {})
        catalog = self.optimization_pack()

        self.screen_header("Estado del pack")

        table = Table(box=box.SQUARE, header_style="cyan", title="Pack")
        table.add_column("Mod")
        table.add_column("Estado")
        table.add_column("Versión")

        for mod in catalog:
            state = mods.get(mod["slug"], {})
            status = state.get("status", "no instalado")

            if status == "installed":
                status_text = "[green]Instalado[/green]"
            elif status == "failed":
                status_text = "[red]Fallido[/red]"
            elif status == "skipped":
                status_text = "[yellow]Saltado[/yellow]"
            else:
                status_text = "[dim]Sin instalar[/dim]"

            table.add_row(mod["name"], status_text, state.get("version", ""))

        console.print(table)


def main():
    if len(sys.argv) > 1 and sys.argv[1] == "--scheduler-daemon":
        Manager().run_scheduler_daemon()
        return

    app = Manager()
    use_alt_screen = sys.stdout.isatty() and sys.stdin.isatty()

    try:
        if use_alt_screen:
            print("\033[?1049h", end="", flush=True)

        app.run_app()

    except KeyboardInterrupt:
        console.print()
        sys.exit(0)

    finally:
        if use_alt_screen:
            print("\033[?1049l", end="", flush=True)


if __name__ == "__main__":
    main()
