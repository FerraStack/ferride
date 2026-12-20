"""Analyse only the guest screen of the two public builds on this disposable emulator."""
from subprocess import Popen, PIPE
import csv
import io

trace = "/data/misc/perfetto-traces/guest.pftrace"
processor = "./trace_processor_shell"
config = b"""
buffers { size_kb: 49152 fill_policy: RING_BUFFER }
duration_ms: 34000
data_sources { config { name: "linux.ftrace" ftrace_config {
  atrace_categories: "input"
  atrace_categories: "view"
  atrace_categories: "gfx"
  atrace_apps: "com.cboyxd.gitlab"
} } }
data_sources { config { name: "linux.process_stats" process_stats_config { scan_all_processes_on_start: true } } }
data_sources { config { name: "android.surfaceflinger.frametimeline" } }
"""

def query(file, sql, stem):
    data = run([processor, "query", file, sql], capture_output=True, timeout=90, text=True)
    if data.returncode:
        raise RuntimeError(data.stderr[-1500:])
    (out / (stem + ".csv")).write_text(data.stdout)
    print(stem, data.stdout[:420], flush=True)
    return list(csv.DictReader(io.StringIO(data.stdout)))

def measure(version, tabs, pid):
    # UI Automator and screen capture are used only outside the recorded interval.
    local = "guest-" + version + ".pftrace"
    with Popen(["adb", "shell", "perfetto", "--txt", "-c", "-", "-o", trace], stdin=PIPE) as p:
        p.stdin.write(config)
        p.stdin.close()
        time.sleep(3)
        assert p.poll() is None, "no recording"
        for _ in range(5):
            for route in routes:
                shell("input", "tap", *tabs[route])
                time.sleep(1.35)
        assert p.poll() is None
        assert p.wait(timeout=39) == 0
    assert shell("pidof",package) == pid
    wait("home")
    adb("pull",trace,local)
    shell("rm", "-f",trace)
    inputs = query(local,"""
        INCLUDE PERFETTO MODULE android.input;
        SELECT event_seq, event_type, event_action, dispatch_ts, receive_ts, dispatch_latency_dur,
               handling_latency_dur, total_latency_dur, end_to_end_latency_dur, frame_id, is_speculative_frame
        FROM android_input_events WHERE process_name='com.cboyxd.gitlab'
        ORDER BY dispatch_ts""",version+"-input")
    frames = query(local,"""
        SELECT app.ts,app.dur,app.display_frame_token,app.surface_frame_token,app.present_type,
               app.jank_type, app.on_time_finish, display.ts + display.dur AS present_ts
        FROM actual_frame_timeline_slice app JOIN process p USING(upid)
        LEFT JOIN actual_frame_timeline_slice display
            ON app.display_frame_token=display.display_frame_token
               AND display.surface_frame_token IS NULL AND display.dur>0
        WHERE p.name = 'com.cboyxd.gitlab' AND app.dur>0 AND app.surface_frame_token IS NOT NULL
        ORDER BY app.ts""",version+"-frames")
    summary = query(local,"""
        SELECT name,value FROM stats WHERE severity='data_loss' AND value > 0
    """, version+"-loss")
    print("Guest taps",version, "events",len(inputs),"frames",len(frames),"loss counters",len(summary))
    assert frames and inputs
