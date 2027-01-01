"""Collect a read-only Voice history snapshot over ADB, or summarize a saved TSV."""
import argparse
from collections import Counter
from datetime import datetime, timedelta, timezone
from pathlib import Path
import subprocess
from time import sleep

KST = timezone(timedelta(hours=9))
URI = "content://com.dudufix.cockpit.diagnostics/history"
LEGACY_URI = "content://com.dudufix.cockpit.voice.diagnostics/history"
HEADER = "utc\telapsed_ms\tversion\tsession\tturn\tevent\tdetails"
TERMINAL = {"NO_SPEECH", "EMPTY_DECODE", "REPEATED_WAKE", "UNKNOWN_COMMAND", "COMMAND_ERROR", "INTERRUPTED", "CANCELLED", "NO_VOLUME"}


def collect(serial, legacy=False, transcripts=False):
    target = ["-s", serial] if serial else []
    uri = LEGACY_URI if legacy else URI + ("-with-text" if transcripts else "")
    command = ["adb", *target, "exec-out", "content", "read", "--uri", uri]
    # Android can time out waiting for a cold provider even as the app starts.
    # 'content read' may then return exit code zero and a Java error on stdout.
    for delay in (0, 2, 5):
        if delay:
            sleep(delay)
        data = subprocess.check_output(command, timeout=90)
        if data and b"Could not find provider" not in data[:256]:
            return data
    if legacy:
        raise ValueError("구형 Dudufix 음성 1.1.3-voice.4가 설치됐는지 확인하세요.")
    raise ValueError("Voice로 전환한 뒤 다시 시도하세요. 구형 Dudufix 음성의 이력은 --legacy로 읽으세요.")


def history_payload(data):
    # FYT 7862S prints startup diagnostics around the content provider's TSV.
    # Save only the provider output. A partial transfer must still fail validation.
    rows = data.splitlines(keepends=True)
    if rows and rows[0].strip() == b"sos start ---- !!" and rows[-1].strip() == b"Decrypt success":
        start = next((i for i, row in enumerate(rows) if row.rstrip(b"\r\n") == HEADER.encode()), None)
        if start is not None:
            return b"".join(rows[start:-1])
    return data


def summarize(data):
    lines = data.decode("utf-8").splitlines()
    if not lines or lines[0] != HEADER or lines[-1] != "# end":
        raise ValueError("이력이 없거나 전송이 끊겼습니다. ADB 연결과 Voice 버전을 확인하세요.")
    turns = {}
    counts, rejects, windows, mic = Counter(), Counter(), Counter(), Counter()
    for line in lines[1:-1]:
        utc, elapsed, version, session, turn, event, info = line.split("\t")
        time = datetime.fromisoformat(utc.replace("Z", "+00:00")).astimezone(KST)
        if event.startswith("TEXT_"):
            continue  # Free text is never parsed as structured event fields.
        fields = dict(item.split("=", 1) for item in info.split())
        key = (session, int(turn))
        counts[event] += 1
        if event in {"WAKE", "TAP"}:
            turns[key] = dict(time=time, start=int(elapsed), version=version, route="tap" if event == "TAP" else fields["route"],
                              first=fields.get("first", "-"), second=fields.get("second", "-"), cue="unconfirmed",
                              command="none", result="incomplete", duration="-")
        elif event == "REJECT":
            rejects[fields["reason"]] += 1
        elif event == "STANDBY":
            for name in ("windows", "no_energy", "below", "single", "continuing", "cooldown"):
                windows[name] += int(fields[name])
        elif event.startswith("MIC_") or event in {"PERMISSION_DENIED", "RETRY", "RETRIES_EXHAUSTED",
                                                 "LIBRARY_ERROR", "SERVICE_BLOCKED"}:
            mic[event] += 1
        elif key in turns:
            item = turns[key]
            if event.startswith("CUE_"):
                item["cue"] = event[4:].lower()
            elif event == "COMMAND":
                item["command"] = fields["type"]
            elif event == "RESULT" or event in TERMINAL:
                item["result"] = fields["status"] if event == "RESULT" else event.lower()
                item["duration"] = int(elapsed) - item["start"]
    return list(turns.values()), counts, rejects, windows, mic


def show_transcripts(data, recent):
    """Display only explicitly requested recognition text, joined to each turn."""
    turns = {}
    rejected = []
    for row in data.decode("utf-8").splitlines()[1:-1]:
        utc, _, _, session, turn, event, info = row.split("\t", 6)
        key = (session, turn)
        at = datetime.fromisoformat(utc.replace("Z", "+00:00")).astimezone(KST)
        if event in {"WAKE", "TAP"}:
            turns[key] = {"at": at, "source": "수동" if event == "TAP" else "호출",
                          "wake": "터치" if event == "TAP" else "-",
                          "command": "-", "reply": "-", "action": "-", "result": "-"}
        elif event == "TEXT_REJECTED":
            rejected.append((at, info.removeprefix("text=")))
        elif key in turns:
            t = turns[key]
            if event in {"TEXT_VERIFIED", "TEXT_DIRECT", "TEXT_COMMAND", "TEXT_PERCENT"}:
                field = {"TEXT_COMMAND": "command", "TEXT_PERCENT": "reply"}.get(event, "wake")
                t[field] = info.removeprefix("text=") or "(빈 결과)"
                if event in {"TEXT_DIRECT", "TEXT_VERIFIED"}:
                    t["source"] = "직접 감지·추정" if event == "TEXT_DIRECT" else "재확인"
            elif event == "COMMAND":
                t["action"] = info.removeprefix("type=")
            elif event == "RESULT" or event in TERMINAL:
                t["result"] = info.removeprefix("status=") if event == "RESULT" else event
    print("최근 인식 문장 (KST)  호출 / 명령 / 추가 답변 / 판단 / 결과")
    for t in list(turns.values())[-recent:]:
        print("{at:%m-%d %H:%M:%S}  [{source}] {wake} / {command} / {reply} / {action} / {result}".format_map(t))
    if rejected:
        print("재확인에서 제외된 호출 후보 (KST)")
        for at, text in rejected[-recent:]:
            print(f"{at:%m-%d %H:%M:%S}  {text or '(빈 결과)'}")
    print("직접 감지된 호출은 별도로 받아쓴 근사값입니다. 감지 후보에 들지 않은 소리는 기록되지 않습니다.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group()
    source.add_argument("--serial", help="adb devices에 표시되는 기기")
    source.add_argument("--input", type=Path, help="기존에 저장한 TSV 파일")
    parser.add_argument("--legacy", action="store_true", help="구형 별도 앱 Dudufix 음성의 이력만 수집")
    parser.add_argument("--transcripts", action="store_true", help="개인용 인식 문장을 포함해 수집하고 표시합니다.")
    parser.add_argument("--recent", type=int, default=10, help="최근 호출 표시 건수")
    args = parser.parse_args()
    if args.legacy and args.transcripts:
        parser.error("구형 앱에는 인식 문장 이력이 없습니다.")
    if args.legacy and args.input:
        parser.error("--legacy는 ADB 수집 시에만 사용하세요.")
    if args.recent < 0:
        parser.error("--recent must be nonnegative")
    try:
        data = args.input.read_bytes() if args.input else collect(args.serial, args.legacy, args.transcripts)
        data = history_payload(data)
        turns, counts, rejects, windows, mic = summarize(data)
        if not args.input:
            directory = Path(__file__).resolve().parents[1] / "dist" / "voice-history"
            directory.mkdir(parents=True, mode=0o700, exist_ok=True)
            suffix = "-legacy.tsv" if args.legacy else "-private.tsv" if args.transcripts else ".tsv"
            dest = directory / (datetime.now(KST).strftime("%Y%m%d-%H%M%S-%f-KST") + suffix)
            # Private snapshots are readable only by the collecting account.
            with dest.open("xb") as stream:
                dest.chmod(0o600)
                stream.write(data)
            print(f"스냅샷 저장  {dest}")
    except (ValueError, OSError, KeyError, subprocess.SubprocessError) as error:
        parser.exit(1, f"이력 수집 실패  {error}\n")
    taps = sum(t["route"] == "tap" for t in turns)
    print(f"보관된 자동 호출 {len(turns)-taps}건  수동 호출 {taps}건  대기 시작 {counts['START']}회")
    print(f"볼륨 재질문 {counts['VOLUME_QUESTION']}회  음성 재생 {counts['PROMPT_PLAYED']}회  생략 {counts['PROMPT_SKIPPED']}회")
    for label, values in [
        ("호출 경로", Counter(t["route"] for t in turns)),
        ("안내음", Counter(t["cue"] for t in turns)),
        ("명령 종류", Counter(t["command"] for t in turns)),
        ("처리 결과", Counter(t["result"] for t in turns)),
        ("마이크 및 서비스", mic), ("재확인 탈락", rejects), ("대기 판정 구간", windows),
    ]:
        print(label, " ".join(f"{name}={count}" for name, count in values.items()) or "-")
    if turns and args.recent:
        print("감지 시각(KST)  버전  경로  연속 점수  안내음  명령  결과  소요(ms)")
        for row in turns[-args.recent:]:
            print("{time:%Y-%m-%d %H:%M:%S}  {version}  {route}  {first}/{second}  {cue}  "
                  "{command}  {result}  {duration}".format_map(row))
    if args.transcripts and args.recent:
        show_transcripts(data, args.recent)
    print("대기 판정 구간은 발화 횟수와 다릅니다. 실제 호출 누락과 오호출은 별도 대조가 필요합니다.")


if __name__ == "__main__":
    main()
