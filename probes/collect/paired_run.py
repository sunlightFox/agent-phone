#!/usr/bin/env python3
"""Interleaved adb collection runner. This tool does not drive scrolling or keep apps alive."""
from __future__ import annotations
import argparse, csv, json, shutil, subprocess, sys
from datetime import datetime, timezone
from pathlib import Path
from typing import Sequence
from adb_collect import AdbCollector, PERF_FIELDS, parse_launch_output, parse_gfxinfo, parse_exit_info, parse_connectivity


def plan(app_id: str, rounds: int, launch_type: str = "cold_all") -> list[dict]:
    # ABBA within every pair of rounds counterbalances order while keeping pair IDs stable.
    sides = ["native", "container", "container", "native"]
    return [{"pair_id": f"{app_id}-{launch_type}-{i//2+1:03d}", "side": sides[i % 4],
             "order_index": i + 1, "launch_type": launch_type} for i in range(rounds * 2)]


def adb_cmd(serial: str | None, *args: str) -> list[str]:
    return ["adb"] + (["-s", serial] if serial else []) + list(args)


def command_sequence(serial: str | None, package: str, kind: str, scroll_seconds: float = 60) -> list[list[str]]:
    prefix = ["adb"] + (["-s", serial] if serial else [])
    commands = []
    if kind in {"cold_launch", "frames", "crash_count"}:
        if kind == "cold_launch": commands.append(prefix + ["shell", "am", "force-stop", package])
        if kind == "cold_launch": commands.append(prefix + ["shell", "am", "start", "-W", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-p", package])
        if kind == "frames":
            commands += [prefix+["shell","dumpsys","gfxinfo",package,"reset"], prefix+["shell","dumpsys","gfxinfo",package]]
        if kind == "crash_count": commands += [prefix+["shell","date","+%s,%z"],prefix+["shell","dumpsys","activity","exit-info",package]]
    commands += [prefix+["shell","dumpsys","connectivity"], prefix+["shell","getprop","ro.build.fingerprint"], prefix+["shell","getprop","ro.product.model"], prefix+["shell","getprop","ro.product.cpu.abi"], prefix+["shell","getprop","ro.build.version.sdk"]]
    commands += [prefix+["shell","dumpsys","display"], prefix+["shell","dumpsys","battery"], prefix+["shell","dumpsys","package",package]]
    return commands


def run_command(command: list[str]) -> str:
    p=subprocess.run(command,text=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
    if p.returncode: raise RuntimeError(f"command failed ({p.returncode}): {' '.join(command)}: {p.stdout.strip()}")
    return p.stdout.strip()


def preflight(serial: str | None, packages: list[str]) -> None:
    if not shutil.which("adb"): raise RuntimeError("adb executable was not found in PATH")
    devices=run_command(["adb","devices"])
    rows=[line.split() for line in devices.splitlines()[1:] if line.strip()]
    if serial:
        state=next((r[1] for r in rows if r[0]==serial),None)
        if state!="device": raise RuntimeError(f"device {serial} is {state or 'not listed'} (must be online and authorized)")
    else:
        online=[r[0] for r in rows if len(r)>1 and r[1]=="device"]
        if len(online)!=1: raise RuntimeError("select --serial when adb does not have exactly one authorized online device")
        serial=online[0]
    for package in packages:
        result=run_command(adb_cmd(serial,"shell","pm","path",package))
        if not result.startswith("package:"): raise RuntimeError(f"package not installed: {package}")


def parse_meta_signals(battery: str, display: str) -> tuple[dict, list[str]]:
    import re
    level=re.search(r"(?m)^\s*level:\s*(\d+)",battery); temp=re.search(r"(?m)^\s*temperature:\s*(\d+)",battery)
    hz=re.search(r"(?i)(?:refreshRate|refresh rate)\s*[:= ]\s*(\d+(?:\.\d+)?)",display)
    values={"battery_percent":int(level.group(1)) if level else None,"temperature_c":int(temp.group(1))/10 if temp else None,"refresh_hz":float(hz.group(1)) if hz else None}
    return values,[name for name,match in (("battery_level",level),("temperature",temp),("refresh_rate",hz)) if not match]


def meta_snapshot(serial: str | None, actor: str, evidence: str, packages: list[str], started: str) -> dict:
    def getprop(key):
        try: return run_command(adb_cmd(serial,"shell","getprop",key)) or None
        except Exception: unavailable.append(key); return None
    unavailable=[]
    data={"fingerprint":getprop("ro.build.fingerprint"),"model":getprop("ro.product.model"),"abi":getprop("ro.product.cpu.abi"),"sdk":getprop("ro.build.version.sdk")}
    try: dumpsys=run_command(adb_cmd(serial,"shell","dumpsys","battery"))
    except Exception: dumpsys=""; unavailable.append("battery_dumpsys")
    import re
    display=""
    try: display=run_command(adb_cmd(serial,"shell","dumpsys","display"))
    except Exception: unavailable.append("display_dumpsys")
    signals,missing=parse_meta_signals(dumpsys,display)
    data.update(signals); unavailable.extend(missing)
    versions={}
    for package in packages:
        try:
            output=run_command(adb_cmd(serial,"shell","dumpsys","package",package))
            found=re.search(r"(?m)^\s*versionName=([^\s]+)",output)
            versions[package]=found.group(1) if found else None
            if not found: unavailable.append("app_version:"+package)
        except Exception: versions[package]=None; unavailable.append("app_version:"+package)
    data["api_unavailable"]=unavailable
    return {"evidence_level":evidence,"source":"paired_run adb collection","actor":actor,"serial":serial,"device":data,"packages":packages,"app_versions":versions,"started_at":started,"ended_at":datetime.now(timezone.utc).isoformat(),"claim":"NOT_CLAIMED"}


def main(argv: Sequence[str] | None=None) -> int:
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--app-id",required=True); p.add_argument("--native-package",required=True); p.add_argument("--container-package",required=True)
    p.add_argument("--actor",choices=["manual","agent"],required=True); p.add_argument("--kind",choices=["cold_launch","frames","crash_count"],default="cold_launch")
    p.add_argument("--rounds",type=int,default=20); p.add_argument("--serial"); p.add_argument("--perf-csv",type=Path,required=True); p.add_argument("--meta",type=Path,required=True)
    p.add_argument("--evidence-level",required=True); p.add_argument("--confirm-real-device",action="store_true"); p.add_argument("--dry-run",action="store_true"); p.add_argument("--yes",action="store_true")
    p.add_argument("--scroll-seconds",type=float,default=60); p.add_argument("--run-minutes",type=float,default=30)
    a=p.parse_args(argv)
    if a.rounds<1: p.error("--rounds must be positive")
    if a.evidence_level=="L3_XIAOMI14" and not (a.confirm_real_device and a.serial): p.error("L3_XIAOMI14 requires --confirm-real-device and --serial")
    if a.dry_run and not a.evidence_level.startswith("L0_"): p.error("dry-run evidence_level must be L0_*")
    if a.yes and not a.dry_run and not a.evidence_level.startswith("L0_"): p.error("--yes may skip prompts only for L0 test collection")
    if a.evidence_level not in {"L0_SYNTHETIC","L0_HOST","L1_EMULATOR","L2_PHYSICAL","L3_XIAOMI14","UNKNOWN"}: p.error("invalid evidence level")
    if not a.dry_run:
        try: preflight(a.serial,[a.native_package,a.container_package])
        except (RuntimeError,OSError) as exc: print(f"preflight failed: {exc}",file=sys.stderr); return 2
    started=datetime.now(timezone.utc).isoformat(); items=plan(a.app_id,a.rounds)
    print(f"actor={a.actor}; separate actor run; output={a.perf_csv}; evidence={a.evidence_level}")
    for x in items: print(f"plan order={x['order_index']} pair={x['pair_id']} side={x['side']} package={a.native_package if x['side']=='native' else a.container_package}")
    for x in items:
        package=a.native_package if x['side']=="native" else a.container_package
        for cmd in command_sequence(a.serial,package,a.kind,a.scroll_seconds): print("adb> "+" ".join(cmd))
    if a.dry_run: return 0
    try:
        collector=AdbCollector(lambda cmd: run_command(((["adb","-s",a.serial] if a.serial else ["adb"])+cmd[1:])))
        fields=PERF_FIELDS+["source","duration_source","evidence_level","guest_ownership","evidence_note","frame_timeline_equivalent","api_unavailable","unwindowed_count","unwindowed_crash_count","unwindowed_anr_count","window_start_iso","window_end_iso"]
        for x in items:
            package=a.native_package if x['side']=="native" else a.container_package
            stability_start=None
            if a.kind=="frames":
                run_command(adb_cmd(a.serial,"shell","dumpsys","gfxinfo",package,"reset"))
                print(f"order {x['order_index']}: scroll continuously for {a.scroll_seconds:g}s using the harness/operator. Runner does not scroll.")
                if not a.yes: input("Press Enter after the verified scroll interval to sample gfxinfo ")
            elif a.kind=="crash_count":
                stability_start=datetime.now(timezone.utc).isoformat()
                print(f"order {x['order_index']}: actor={a.actor}; keep {package} active continuously for {a.run_minutes:g} minutes. Runner does not keep it alive. Press Enter only after the verified interval, then exit-info is sampled.")
                if not a.yes: input("Press Enter after the continuous run interval ")
            elif a.actor=="manual":
                print(f"order {x['order_index']}: operator confirmation for {a.kind} on {package}; adb launch timing is still measured by am start -W.")
                if not a.yes: input("Press Enter when ready to collect this round ")
            perf,_=collector.collect(a.kind,package,a.app_id,x['side'],x['pair_id'],None,x['order_index'],a.scroll_seconds if a.kind=="frames" else None,a.run_minutes if a.kind=="crash_count" else None,a.actor)
            if perf:
                if stability_start:
                    perf["window_start_iso"]=stability_start
                    perf["window_end_iso"]=datetime.now(timezone.utc).isoformat()
                with a.perf_csv.open("a",newline="",encoding="utf-8") as f:
                    w=csv.DictWriter(f,fieldnames=fields,extrasaction="ignore")
                    if a.perf_csv.stat().st_size==0: w.writeheader()
                    w.writerow(perf)
        a.meta.write_text(json.dumps(meta_snapshot(a.serial,a.actor,a.evidence_level,[a.native_package,a.container_package],started),indent=2)+"\n",encoding="utf-8")
    except (OSError,RuntimeError,ValueError) as exc: print(f"collection failed: {exc}",file=sys.stderr); return 2
    return 0
if __name__=="__main__": raise SystemExit(main())
