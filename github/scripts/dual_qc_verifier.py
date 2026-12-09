import glob
import json
import os
import subprocess
import sys
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET

BASE_REF = os.environ.get("BASE_REF", "main").strip()
MIN_TESTS = int(os.environ.get("MIN_BASELINE_TESTS", "0"))
MAX_FILES = int(os.environ.get("MAX_CHANGED_FILES", "15"))
REPORT_DIR = os.environ.get("JUNIT_REPORT_DIR", "./qc-junit-reports").strip()
REQUIRE_XML = os.environ.get("REQUIRE_JUNIT_XML", "true").lower() == "true"
API_KEY = os.environ.get("GEMINI_API_KEY", "").strip()
MODEL_NAME = os.environ.get("GEMINI_MODEL", "gemini-2.5-pro").strip()

ASSERT_TOKENS = ("@Test", "assert", "expect(", "verify(")
SKIP_TOKENS = ("@Ignore", "test.skip(", "it.skip(", "xit(", "xdescribe(")
SELF_PATH = ".github/scripts/dual_qc_verifier.py"


def run_git(args):
    res = subprocess.run(
        ["git"] + args,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    return res.stdout


def get_head_sha():
    env_sha = os.environ.get("EXPECTED_HEAD_SHA", "").strip()
    if env_sha:
        return env_sha
    return run_git(["rev-parse", "HEAD"]).strip()


def verify_junit_xml():
    xml_files = glob.glob(f"{REPORT_DIR}/**/*.xml", recursive=True)
    total_tests, failures, errors, skipped = 0, 0, 0, 0
    for path in xml_files:
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            continue
        suites = [root] if root.tag == "testsuite" else root.findall(".//testsuite")
        for suite in suites:
            total_tests += int(suite.attrib.get("tests", 0))
            failures += int(suite.attrib.get("failures", 0))
            errors += int(suite.attrib.get("errors", 0))
            skipped += int(suite.attrib.get("skipped", 0))
    return len(xml_files), total_tests, failures, errors, skipped


def analyze_diff():
    diff_range = f"origin/{BASE_REF}...HEAD"
    changed_files = [
        f.strip()
        for f in run_git(["diff", "--name-only", diff_range]).splitlines()
        if f.strip()
    ]
    test_diff = run_git(
        ["diff", diff_range, "--", "*Test*", "*test*", "*Spec*", "*spec*"]
    )

    added_asserts, removed_asserts, newly_skipped = 0, 0, 0
    for line in test_diff.splitlines():
        if line.startswith("+") and not line.startswith("+++"):
            if any(k in line for k in ASSERT_TOKENS):
                added_asserts += 1
            if any(k in line for k in SKIP_TOKENS):
                newly_skipped += 1
        elif line.startswith("-") and not line.startswith("---"):
            if any(k in line for k in ASSERT_TOKENS):
                removed_asserts += 1

    code_diff = run_git(
        [
            "diff",
            diff_range,
            "--",
            ".",
            f":(exclude){SELF_PATH}",
            ":(exclude)*.lock",
            ":(exclude)*package-lock.json",
        ]
    )
    return changed_files, added_asserts, removed_asserts, newly_skipped, code_diff


def call_ai_architect(head_sha, diff_text, total_tests, changed_files):
    if not diff_text.strip():
        return {
            "verdict": "PASS",
            "summary": "ไม่พบส่วนต่างของซอร์สโค้ดที่ต้องตรวจสอบเพิ่มเติม",
            "findings": [],
        }

    prompt = f"""คุณคือ Principal Systems Architect ฝ่ายตรวจสอบอิสระตามมาตรฐาน Dual QC Zero-Trust
จงตรวจสอบ Git Diff ของ Commit {head_sha}
ข้อมูลประกอบ: รันเทสต์ผ่านจริง {total_tests} ข้อ | แก้ไขไฟล์ทั้งหมด {len(changed_files)} ไฟล์

เกณฑ์สกัดกั้นระดับวิกฤต (หากพบข้อใดข้อหนึ่งต้องตัดสิน BLOCK ทันที):
1. Concurrency & Lifecycle: กลืน CancellationException, บล็อก Main Thread, ไม่ล้าง Job reference ก่อนเปลี่ยนสถานะว่าง/ผิดพลาด หรือปล่อยให้ Callback เก่าทับสถานะงานใหม่
2. Resource & Test Pollution: ไม่ปิด Executor/Database/Scope ในขั้นตอนจบเทสต์ หรือเสี่ยงทำให้เทสต์คลาสถัดไปค้าง
3. Data & OS Safety: เสี่ยงข้อมูลสูญหายเงียบ (เช่น REPLACE ชน ON DELETE CASCADE), เขียนไฟล์สำคัญโดยไม่ผ่านไฟล์พัก หรือแก้ปลายเหตุจนทำฟีเจอร์เดิมพัง

ตอบเป็น JSON เท่านั้นตามโครงสร้างนี้:
{{
  "verdict": "PASS" หรือ "BLOCK",
  "summary": "สรุปผลการตรวจสั้นกระชับภาษาไทย 1-2 ประโยค",
  "findings": ["ชื่อไฟล์:บรรทัด - ปัญหาที่พบและวิธีแก้ที่ถูกต้อง (ถ้าผ่านให้ใส่ลิสต์ว่าง)"]
}}

Git Diff:
{diff_text[:65000]}"""

    url = f"https://generativelanguage.googleapis.com/v1beta/models/{MODEL_NAME}:generateContent?key={API_KEY}"
    payload = {
        "contents": [{"parts": [{"text": prompt}]}],
        "generationConfig": {
            "responseMimeType": "application/json",
            "temperature": 0.1,
        },
    }
    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers={"Content-Type": "application/json"},
    )
    try:
        with urllib.request.urlopen(req, timeout=120) as resp:
            body = json.loads(resp.read().decode("utf-8"))
            raw_text = body["candidates"][0]["content"]["parts"][0]["text"].strip()
            if raw_text.startswith("```"):
                raw_text = raw_text.strip("`").removeprefix("json").strip()
            return json.loads(raw_text)
    except urllib.error.HTTPError as e:
        err_detail = e.read().decode("utf-8", errors="replace")[:300]
        return {
            "verdict": "BLOCK",
            "summary": f"เรียก API ผู้ตรวจไม่สำเร็จ (HTTP {e.code})",
            "findings": [f"ตรวจสอบคีย์หรือโควตา API: {err_detail}"],
        }
    except Exception as e:
        return {
            "verdict": "BLOCK",
            "summary": f"เกิดข้อผิดพลาดระหว่างประมวลผลผลตรวจ AI ({type(e).__name__})",
            "findings": [str(e)],
        }


def main():
    head_sha = get_head_sha()
    hard_errors = []

    xml_count, total_tests, failures, errors, skipped = verify_junit_xml()
    changed_files, added_asserts, removed_asserts, newly_skipped, code_diff = analyze_diff()

    if REQUIRE_XML and xml_count == 0:
        hard_errors.append(f"ไม่พบไฟล์รายงานผลเทสต์ JUnit XML ในโฟลเดอร์ {REPORT_DIR}")
    if failures > 0 or errors > 0:
        hard_errors.append(f"พบเทสต์ตกจากรายงาน XML จริง (failures={failures}, errors={errors})")
    if total_tests < MIN_TESTS:
        hard_errors.append(f"จำนวนเทสต์รวมต่ำกว่าเกณฑ์ขั้นต่ำ ({total_tests} < {MIN_TESTS} ข้อ)")
    if len(changed_files) > MAX_FILES:
        hard_errors.append(f"แก้ไขไฟล์เกินขนาด Batch สูงสุด ({len(changed_files)} > {MAX_FILES} ไฟล์)")
    if newly_skipped > 0:
        hard_errors.append(f"ตรวจพบคำสั่งปิดข้ามเทสต์เพิ่มเข้ามาใหม่ ({newly_skipped} จุด)")
    if removed_asserts > added_asserts:
        hard_errors.append(
            f"ตรวจพบการลดทอนความเข้มเทสต์ (ลบเงื่อนไข {removed_asserts} จุด แต่เพิ่มเพียง {added_asserts} จุด)"
        )

    if not API_KEY:
        hard_errors.append("ไม่พบค่า GEMINI_API_KEY ในระบบ GitHub Secrets")

    ai_result = {
        "verdict": "BLOCK",
        "summary": "ข้ามการตรวจ AI ชั่วคราวเนื่องจากยังไม่ผ่านด่านกฎเหล็กพื้นฐาน",
        "findings": [],
    }
    if not hard_errors:
        ai_result = call_ai_architect(head_sha, code_diff, total_tests, changed_files)

    verdict = str(ai_result.get("verdict", "BLOCK")).upper()
    final_pass = (not hard_errors) and (verdict == "PASS")
    badge = "PASS — อนุมัติให้รวมโค้ดได้" if final_pass else "BLOCK — ห้ามรวมโค้ดเด็ดขาด"

    lines = [
        f"## ผลตรวจ Dual QC Gatekeeper: {badge}",
        f"- **Locked Head SHA:** {head_sha}",
        f"- **ผลเทสต์ยืนยันจาก XML:** ผ่าน {total_tests} ข้อ (ตก {failures + errors} | ข้าม {skipped} | เกณฑ์ขั้นต่ำ {MIN_TESTS} ข้อ)",
        f"- **ขอบเขตไฟล์ที่แก้:** {len(changed_files)}/{MAX_FILES} ไฟล์ | **เงื่อนไขเทสต์ (+/-):** +{added_asserts} / -{removed_asserts}",
        f"- **ความเห็นจาก AI Architect:** {ai_result.get('summary', '-')}",
    ]

    if hard_errors:
        lines.append("\n### กฎเหล็กที่ติดปัญหา")
        for err in hard_errors:
            lines.append(f"- {err}")

    findings = ai_result.get("findings") or []
    if findings:
        lines.append("\n### จุดเสี่ยงที่ต้องแก้ไขก่อนส่งตรวจรอบถัดไป")
        for item in findings:
            lines.append(f"- {item}")

    report_text = "\n".join(lines) + "\n"
    with open("qc_report.md", "w", encoding="utf-8") as f:
        f.write(report_text)

    print(report_text)
    if not final_pass:
        sys.exit(1)


if __name__ == "__main__":
    main()
