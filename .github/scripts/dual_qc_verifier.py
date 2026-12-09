import glob
import json
import os
import re
import subprocess
import sys
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET

BASE_REF = os.environ.get("BASE_REF", "main").strip()
MIN_BASELINE_TESTS = int(os.environ.get("MIN_BASELINE_TESTS", "180"))
MAX_FILES = int(os.environ.get("MAX_CHANGED_FILES", "15"))
REPORT_DIR = os.environ.get("JUNIT_REPORT_DIR", "qc-junit-reports").strip()
REQUIRE_XML = os.environ.get("REQUIRE_JUNIT_XML", "true").lower() == "true"
API_KEY = os.environ.get("GEMINI_API_KEY", "").strip()
MODEL_NAME = os.environ.get("GEMINI_MODEL", "gemini-2.5-pro").strip()
GITHUB_TOKEN = os.environ.get("GITHUB_TOKEN", "").strip()
GITHUB_REPOSITORY = os.environ.get("GITHUB_REPOSITORY", "").strip()
PR_NUMBER = os.environ.get("PR_NUMBER", "").strip()

ASSERT_TOKENS = ("@Test", "assert", "expect(", "verify(")
SKIP_TOKENS = ("@Ignore", "test.skip(", "it.skip(", "xit(", "xdescribe(")
SELF_PATH = ".github/scripts/dual_qc_verifier.py"
COMMENT_MARKER = "<!-- ATHENS-DUAL-QC -->"
PROTECTED_FILES = {"SystemShellBridge.kt", "GeminiRestClient.kt"}
PROTECTED_CHANGE = re.compile(r"(?i)\\btimeout\\b|\\bcoerceIn\\s*\\(")


def run_git(args):
    res = subprocess.run(
        ["git"] + args,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
    )
    if res.returncode != 0:
        raise RuntimeError(f"git {' '.join(args)} failed: {res.stderr.strip()}")
    return res.stdout


def get_head_sha():
    env_sha = os.environ.get("EXPECTED_HEAD_SHA", "").strip()
    return env_sha or run_git(["rev-parse", "HEAD"]).strip()


def verify_junit_xml():
    xml_files = glob.glob(f"{REPORT_DIR}/**/*.xml", recursive=True)
    total_tests = failures = errors = skipped = 0
    valid_files = 0
    for path in xml_files:
        try:
            root = ET.parse(path).getroot()
        except (ET.ParseError, OSError):
            continue
        valid_files += 1
        suites = [root] if root.tag == "testsuite" else root.findall(".//testsuite")
        for suite in suites:
            total_tests += int(suite.attrib.get("tests", 0))
            failures += int(suite.attrib.get("failures", 0))
            errors += int(suite.attrib.get("errors", 0))
            skipped += int(suite.attrib.get("skipped", 0))
    return valid_files, total_tests, failures, errors, skipped


def analyze_diff():
    diff_range = f"origin/{BASE_REF}...HEAD"
    changed_files = [
        path.strip()
        for path in run_git(["diff", "--name-only", diff_range]).splitlines()
        if path.strip()
    ]
    test_diff = run_git(
        ["diff", diff_range, "--", "*Test*", "*test*", "*Spec*", "*spec*"]
    )

    added_asserts = removed_asserts = newly_skipped = 0
    for line in test_diff.splitlines():
        if line.startswith("+") and not line.startswith("+++"):
            if any(token in line for token in ASSERT_TOKENS):
                added_asserts += 1
            if any(token in line for token in SKIP_TOKENS):
                newly_skipped += 1
        elif line.startswith("-") and not line.startswith("---"):
            if any(token in line for token in ASSERT_TOKENS):
                removed_asserts += 1

    full_diff = run_git(
        [
            "diff", "--unified=3", diff_range, "--",
            ".", f":(exclude){SELF_PATH}", ":(exclude)*.lock",
            ":(exclude)*package-lock.json",
        ]
    )
    protected_hits = []
    current_file = None
    for line in full_diff.splitlines():
        if line.startswith("+++ b/"):
            current_file = line[6:]
        elif line.startswith(("+", "-")) and not line.startswith(("+++", "---")):
            if current_file and current_file.rsplit("/", 1)[-1] in PROTECTED_FILES:
                if PROTECTED_CHANGE.search(line[1:]):
                    protected_hits.append(f"{current_file}: {line[1:].strip()}")
    return changed_files, added_asserts, removed_asserts, newly_skipped, full_diff, protected_hits


def call_ai_architect(head_sha, diff_text, total_tests, changed_files):
    if not diff_text.strip():
        return {
            "verdict": "PASS",
            "summary": "ไม่พบส่วนต่างของซอร์สโค้ดที่ต้องตรวจสอบเพิ่มเติม",
            "findings": [],
        }

    prompt = f"""คุณคือ Principal Systems Architect ฝ่ายตรวจสอบอิสระตามมาตรฐาน Dual QC Zero-Trust ของ ATHENSv3.0
จงตรวจสอบ Git Diff ของ Commit {head_sha}
ข้อมูลประกอบ: จำนวนเทสต์ที่อ่านจาก JUnit XML จริง {total_tests} ข้อ | แก้ไขไฟล์ทั้งหมด {len(changed_files)} ไฟล์

เกณฑ์สกัดกั้นระดับวิกฤต (หากพบข้อใดข้อหนึ่งต้องตัดสิน BLOCK):
1. Concurrency & Lifecycle: ต้องใช้ Dispatchers.IO สำหรับงาน I/O, ห้ามใช้ GlobalScope, ห้ามกลืนหรือแปลง CancellationException, ห้ามบล็อก Main Thread และต้องจัดการ Job/Callback lifecycle อย่างถูกต้อง
2. ATHENS Obsidian Gold UI: ตรวจธีม Obsidian Gold ว่าห้ามมีสีฟ้าหรือไซแอนเด่นกว่าสีแดง (blue > red ในค่าสี RGB) และห้ามนำสีฟ้า/ไซแอนไปใช้เป็นสีหลักหรือ accent
3. Resource & Test Pollution: ต้องปิด Executor/Database/Scope ในขั้นตอนจบเทสต์ และไม่ทำให้เทสต์คลาสถัดไปค้าง
4. Data & OS Safety: ห้ามเสี่ยงข้อมูลสูญหายเงียบ, ห้ามแก้ปลายเหตุจนฟีเจอร์เดิมพัง และต้องรักษา timeout/cancellation semantics
5. Security: ตรวจ permission boundary, secret leakage, unsafe shell execution และ trust boundary ทุกจุด

ตอบเป็น JSON เท่านั้นตามโครงสร้างนี้:
{{
  "verdict": "PASS" หรือ "BLOCK",
  "summary": "สรุปผลการตรวจสั้นกระชับภาษาไทย 1-2 ประโยค",
  "findings": ["ชื่อไฟล์:บรรทัด - ปัญหาที่พบและวิธีแก้ที่ถูกต้อง (ถ้าผ่านให้ใส่ลิสต์ว่าง)"]
}}

Git Diff:
{diff_text[:65000]}"""

    url = (
        f"https://generativelanguage.googleapis.com/v1beta/models/"
        f"{MODEL_NAME}:generateContent?key={API_KEY}"
    )
    payload = {
        "contents": [{"parts": [{"text": prompt}]}],
        "generationConfig": {
            "responseMimeType": "application/json",
            "temperature": 0.1,
        },
    }
    request = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers={"Content-Type": "application/json"},
    )
    try:
        with urllib.request.urlopen(request, timeout=120) as response:
            body = json.loads(response.read().decode("utf-8"))
            raw_text = body["candidates"][0]["content"]["parts"][0]["text"].strip()
            if raw_text.startswith("```"):
                raw_text = raw_text.strip("`").removeprefix("json").strip()
            result = json.loads(raw_text)
            if str(result.get("verdict", "")).upper() not in {"PASS", "BLOCK"}:
                raise ValueError("AI response has an invalid verdict")
            if not isinstance(result.get("findings", []), list):
                raise ValueError("AI response findings must be a list")
            return result
    except urllib.error.HTTPError as error:
        detail = error.read().decode("utf-8", errors="replace")[:500]
        return {
            "verdict": "BLOCK",
            "summary": f"เรียก API ผู้ตรวจไม่สำเร็จ (HTTP {error.code})",
            "findings": [f"ตรวจสอบคีย์หรือโควตา API: {detail}"],
        }
    except Exception as error:
        return {
            "verdict": "BLOCK",
            "summary": f"เกิดข้อผิดพลาดระหว่างประมวลผลผลตรวจ AI ({type(error).__name__})",
            "findings": [str(error)],
        }


def post_pr_comment(body):
    if not (GITHUB_TOKEN and GITHUB_REPOSITORY and PR_NUMBER):
        raise RuntimeError("Missing GITHUB_TOKEN, GITHUB_REPOSITORY, or PR_NUMBER")
    api = f"https://api.github.com/repos/{GITHUB_REPOSITORY}/issues/{PR_NUMBER}/comments"
    headers = {
        "Accept": "application/vnd.github+json",
        "Authorization": f"Bearer {GITHUB_TOKEN}",
        "X-GitHub-Api-Version": "2022-11-28",
        "Content-Type": "application/json",
    }
    list_request = urllib.request.Request(api, headers=headers)
    with urllib.request.urlopen(list_request, timeout=30) as response:
        comments = json.loads(response.read().decode("utf-8"))
    existing = next(
        (
            comment for comment in comments
            if COMMENT_MARKER in comment.get("body", "")
            and comment.get("user", {}).get("type") == "Bot"
        ),
        None,
    )
    payload = json.dumps({"body": f"{COMMENT_MARKER}\n{body}"}).encode("utf-8")
    if existing:
        url = f"{api}/{existing['id']}"
        request = urllib.request.Request(url, data=payload, headers=headers, method="PATCH")
    else:
        request = urllib.request.Request(api, data=payload, headers=headers, method="POST")
    with urllib.request.urlopen(request, timeout=30) as response:
        response.read()


def main():
    head_sha = get_head_sha()
    hard_errors = []

    try:
        xml_count, total_tests, failures, errors, skipped = verify_junit_xml()
        changed_files, added_asserts, removed_asserts, newly_skipped, code_diff, protected_hits = analyze_diff()
    except Exception as error:
        print(f"Dual QC infrastructure error: {error}", file=sys.stderr)
        sys.exit(2)

    if REQUIRE_XML and xml_count == 0:
        hard_errors.append(f"ไม่พบ JUnit XML ที่อ่านได้ใน {REPORT_DIR}")
    if failures or errors:
        hard_errors.append(f"พบเทสต์ตกจาก XML จริง (failures={failures}, errors={errors})")
    if total_tests < MIN_BASELINE_TESTS:
        hard_errors.append(
            f"จำนวนเทสต์ต่ำกว่า baseline ({total_tests} < {MIN_BASELINE_TESTS})"
        )
    if len(changed_files) > MAX_FILES:
        hard_errors.append(f"แก้ไขไฟล์เกิน Batch สูงสุด ({len(changed_files)} > {MAX_FILES})")
    if newly_skipped:
        hard_errors.append(f"เพิ่มคำสั่ง skip/ignore เทสต์ {newly_skipped} จุด")
    if removed_asserts > added_asserts:
        hard_errors.append(
            f"ลดทอน assertion (ลบ {removed_asserts} จุด แต่เพิ่ม {added_asserts} จุด)"
        )
    if protected_hits:
        hard_errors.append(
            "HARD ERROR: Diff แตะค่า Timeout หรือ coerceIn ในไฟล์ SystemShellBridge.kt / GeminiRestClient.kt: "
            + " | ".join(protected_hits[:10])
        )
    if not API_KEY:
        hard_errors.append("ไม่พบ GEMINI_API_KEY ใน GitHub Secrets")

    ai_result = {
        "verdict": "BLOCK",
        "summary": "ข้าม AI Architect เนื่องจากไม่ผ่านกฎเหล็กพื้นฐาน",
        "findings": [],
    }
    if not hard_errors:
        ai_result = call_ai_architect(head_sha, code_diff, total_tests, changed_files)

    final_pass = not hard_errors and str(ai_result.get("verdict", "BLOCK")).upper() == "PASS"
    badge = "PASS — QC ผ่าน" if final_pass else "BLOCK — ห้าม Merge"
    lines = [
        f"## ATHENSv3.0 Dual QC Gatekeeper: {badge}",
        f"- **Locked PR Head SHA:** {head_sha}",
        f"- **JUnit XML:** {total_tests} tests | failures={failures} | errors={errors} | skipped={skipped}",
        f"- **Baseline:** {MIN_BASELINE_TESTS} tests | **XML files:** {xml_count}",
        f"- **Changed files:** {len(changed_files)}/{MAX_FILES}",
        f"- **Test assertions (+/-):** +{added_asserts} / -{removed_asserts}",
        f"- **AI Architect:** {ai_result.get('summary', '-')}",
    ]
    if hard_errors:
        lines.append("\n### Hard Errors")
        lines.extend(f"- {item}" for item in hard_errors)
    findings = ai_result.get("findings") or []
    if findings:
        lines.append("\n### Findings")
        lines.extend(f"- {item}" for item in findings)

    report = "\n".join(lines)
    try:
        post_pr_comment(report)
    except Exception as error:
        final_pass = False
        report += f"\n\n### Comment publishing error\n- {type(error).__name__}: {error}"
        print(report)
        sys.exit(2)

    with open("qc_report.md", "w", encoding="utf-8") as output:
        output.write(report + "\n")
    print(report)
    if not final_pass:
        sys.exit(1)


if __name__ == "__main__":
    main()
