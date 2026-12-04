# Org A: Acme University

A fictional university. Its assistant answers students' questions about scholarships, attendance
and the academic calendar. The scholarship rules are written so that the three System 1
decisions (`merit_eligibility`, `policy_category`, `scholarship_strength`) have something real
to decide.

All three PDFs are synthetic and use the 10-point GPA scale and euro amounts.

## The PDFs

Ten pages in total, 21 KB.

### Scholarship_Rules.pdf (5 pages, 10 KB)

| Page | Content |
|---|---|
| 1 | About the rules: three scholarships; only one university-funded scholarship at a time (external awards combine); GPA means the cumulative GPA on the **10-point scale**, and other scales need an official conversion from the Scholarships Office |
| 2 | **Merit Scholarship.** Eligible only if all three hold: year 2 or above, GPA **7.5** or higher, no other university-funded scholarship. A Sports Scholarship holder can give it up in writing and becomes eligible from the next semester. Award: 50% of tuition, up to €4,000. Renewal: GPA 7.5 and 85% attendance |
| 3 | **Sports Scholarship.** Varsity team, GPA **6.0**, any year, €2,500, 75% attendance. Also a Merit vs Sports comparison table |
| 4 | **Community Leadership Award** (year 2+, GPA 6.5, €1,500). **How applications are ranked:** the strength score (GPA/10 × 50, year/4 × 20, 10 per activity up to 3) and its bands: strong 75+, moderate 50–74, weak below 50 |
| 5 | **How to apply.** Opens 1 September, closes **15 October 2026, 23:59**; seven steps in the Student Portal; results by 30 November; accept within 14 days. Appeals within 10 working days |

### Attendance_Policy.pdf (3 pages, 6 KB)

| Page | Content |
|---|---|
| 1 | Minimum attendance **75%** per course, recorded by QR code; 65–75% means a warning and a chance of condonation; below 65% means barred from the exam and repeating the course |
| 2 | Excused absences (evidence within 5 working days), condonation (at most twice per degree), attendance needed to keep a scholarship (Merit 85%, Sports 75%) |
| 3 | **Leave of absence:** four steps, with the request due at least **4 weeks** before the semester and a Faculty Office decision within 10 working days. At most two semesters; scholarships paused; tuition refunded minus €200; give notice of return 6 weeks ahead |

### Academic_Calendar.pdf (2 pages, 5 KB)

| Page | Content |
|---|---|
| 1 | Autumn 2026 and spring 2027 dates, among them the scholarship window (1 Sep to **15 Oct**), results (30 Nov), exams and the spring leave-of-absence deadline (4 Jan 2027) |
| 2 | Resit exams (register by 2 Aug; resits 16–27 Aug 2027), public holidays, key contacts |

## Overlaps worth knowing

They are deliberate:

- The **15 October** deadline appears on Scholarship_Rules page 5 and on Academic_Calendar page 1, so either is a correct citation.
- The scholarship **attendance thresholds** (85% / 75%) appear in both Scholarship_Rules and Attendance_Policy.
- Acme's "leave of absence" is for **students**. Globex's (org B) is for **employees**, with a different process. Asking both assistants the same question (A4 and B3) shows each answering from its own documents.

The questions and expected answers are in [`../test-questions.md`](../test-questions.md); the
sources and the generator are described in [`../README.md`](../README.md).
