//! Every pathological snippet body, expanded in a process of its own under an address-space cap and a
//! CPU-time cap, so what it costs does not depend on any other test. The target has its own `main`
//! (`harness = false`): run plainly it starts itself once per case and fails when a case does not end
//! in its refusal inside the bounds; the measured numbers go to the output.

#[cfg(not(target_os = "linux"))]
fn main() {
    println!("snippet resources: skipped, the caps and the measurements are Linux's");
}

#[cfg(target_os = "linux")]
fn main() {
    linux::main();
}

#[cfg(target_os = "linux")]
mod linux {
    use ferride_workspace::snippets::{ExpandError, ExpandOptions, MAX_OUTPUT, MAX_STEPS, expand};
    use std::process::Command;
    use std::time::Instant;

    /// What a child may map in all, its binary included (`ulimit -v`, KiB).
    const ADDRESS_SPACE_KIB: u64 = 256 * 1024;
    /// What a child may hold resident at its peak, KiB.
    const PEAK_RESIDENT_KIB: u64 = 64 * 1024;
    /// The processor time a child may use (`ulimit -t`, seconds): a case that runs away ends.
    const CPU_SECONDS: u64 = 60;

    struct Case {
        name: &'static str,
        body: String,
        indent: String,
        tab: String,
        variable: String,
        expected: &'static [ExpandError],
    }

    fn case(name: &'static str, body: String, expected: &'static [ExpandError]) -> Case {
        Case {
            name,
            body,
            indent: String::new(),
            tab: "\t".to_owned(),
            variable: String::new(),
            expected,
        }
    }

    const NAMES: [&str; 9] = [
        "indentation",
        "wide-tab",
        "variable-value",
        "copied-default",
        "nesting",
        "default-chain",
        "doubling-defaults",
        "ranges",
        "steps",
    ];

    fn build(name: &str) -> Case {
        match name {
            // 16,384 newlines after a 65,536-unit indentation: about 1 GiB of text.
            "indentation" => Case {
                indent: " ".repeat(65_536),
                ..case(
                    "indentation",
                    format!("x{}", "\n".repeat(16_384)),
                    &[ExpandError::TooLong],
                )
            },
            // 8,000 leading tabs, each a 65,536-unit tab: about 500 MiB.
            "wide-tab" => Case {
                tab: " ".repeat(65_536),
                ..case(
                    "wide-tab",
                    format!("\n{}", "\t".repeat(8_000)),
                    &[ExpandError::TooLong],
                )
            },
            "variable-value" => Case {
                variable: "é".repeat(MAX_OUTPUT),
                ..case(
                    "variable-value",
                    "a$CLIPBOARD".to_owned(),
                    &[ExpandError::TooLong],
                )
            },
            // A 128 KiB default shown by 4,000 mirrors: about 500 MiB.
            "copied-default" => case(
                "copied-default",
                format!("${{1:{}}}{}", "x".repeat(131_072), "$1".repeat(4_000)),
                &[ExpandError::TooLong],
            ),
            "nesting" => {
                let open: String = (1..=100_000).map(|i| format!("${{{i}:")).collect();
                case(
                    "nesting",
                    format!("{open}x{}", "}".repeat(100_000)),
                    &[ExpandError::TooDeep],
                )
            }
            "default-chain" => {
                let links: String = (1..100_000).map(|i| format!("${{{i}:${}}}", i + 1)).collect();
                case(
                    "default-chain",
                    format!("{links}${{100000:x}}"),
                    &[ExpandError::TooDeep],
                )
            }
            // Each stop shows the next one twice: 2^30 copies of the last if it were rendered.
            "doubling-defaults" => {
                let links: String = (1..30)
                    .map(|i| format!("${{{i}:${}${}}}", i + 1, i + 1))
                    .collect();
                case(
                    "doubling-defaults",
                    format!("{links}${{30:x}}"),
                    &[ExpandError::TooManyRanges, ExpandError::TooComplex],
                )
            }
            "ranges" => case("ranges", "$1".repeat(100_000), &[ExpandError::TooManyRanges]),
            "steps" => case(
                "steps",
                "$CLIPBOARD".repeat(MAX_STEPS + 1),
                &[ExpandError::TooComplex],
            ),
            other => panic!("no case named {other}"),
        }
    }

    /// A `kB` line of `/proc/self/status`.
    fn status_kib(field: &str) -> u64 {
        let status = std::fs::read_to_string("/proc/self/status").expect("/proc/self/status");
        status
            .lines()
            .find_map(|l| l.strip_prefix(field)?.strip_prefix(':'))
            .and_then(|v| v.trim().trim_end_matches(" kB").parse().ok())
            .unwrap_or_else(|| panic!("no {field} in /proc/self/status"))
    }

    fn run_case(name: &str) {
        let case = build(name);
        let value = case.variable.clone();
        let variables = move |_: &str| Some(value.clone()).filter(|v| !v.is_empty());
        let options = ExpandOptions {
            indent: &case.indent,
            tab: &case.tab,
        };
        let start = Instant::now();
        let result = expand(&case.body, options, &variables);
        let elapsed = start.elapsed();
        let (resident, mapped) = (status_kib("VmHWM"), status_kib("VmPeak"));
        let error = match result {
            Err(e) => e,
            Ok(e) => panic!("{}: expanded to {} bytes, not refused", case.name, e.text.len()),
        };
        println!(
            "snippet resource [{}]: pid {}, body {} bytes, refused as {error:?}, expand took {:.1} ms, \
             peak resident {resident} KiB, peak mapped {mapped} KiB",
            case.name,
            std::process::id(),
            case.body.len(),
            elapsed.as_secs_f64() * 1000.0,
        );
        assert!(
            case.expected.contains(&error),
            "{}: {error:?}, expected one of {:?}",
            case.name,
            case.expected
        );
        assert!(
            resident <= PEAK_RESIDENT_KIB,
            "{}: {resident} KiB resident at the peak, the bound is {PEAK_RESIDENT_KIB}",
            case.name
        );
    }

    pub fn main() {
        let args: Vec<String> = std::env::args().skip(1).collect();
        if let [flag, name] = args.as_slice()
            && flag == "--case"
        {
            run_case(name);
            return;
        }
        let exe = std::env::current_exe().expect("this test's own path");
        println!(
            "snippet resources: {} {}, {} processors, {} build, one process per case, one run each, \
             caps {ADDRESS_SPACE_KIB} KiB address space and {CPU_SECONDS} s processor time, \
             bound {PEAK_RESIDENT_KIB} KiB peak resident",
            std::env::consts::OS,
            std::env::consts::ARCH,
            std::thread::available_parallelism().map_or(0, |n| n.get()),
            if cfg!(debug_assertions) {
                "debug"
            } else {
                "release"
            },
        );
        let mut failed = Vec::new();
        for name in NAMES {
            // The shell sets the caps on itself and becomes the case, which inherits them.
            let output = Command::new("sh")
                .arg("-c")
                .arg(format!(
                    "ulimit -v {ADDRESS_SPACE_KIB} && ulimit -t {CPU_SECONDS} && exec \"$0\" --case \"$1\""
                ))
                .arg(&exe)
                .arg(name)
                .output()
                .expect("sh runs");
            print!("{}", String::from_utf8_lossy(&output.stdout));
            if !output.status.success() {
                println!(
                    "snippet resource [{name}]: FAILED, {}\n{}",
                    output.status,
                    String::from_utf8_lossy(&output.stderr)
                );
                failed.push(name);
            }
        }
        assert!(failed.is_empty(), "snippet resource cases failed: {failed:?}");
        println!("snippet resources: {} cases passed", NAMES.len());
    }
}
