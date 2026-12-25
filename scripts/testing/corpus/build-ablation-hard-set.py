"""Builds tests/rag-evaluation/src/test/resources/golden/ablation-hard-grounding-v1.json, the hard set the paid
ablation asks (AblationEvaluation.DATASETS). Synthetic and deterministic; run after editing the cases:

    python3 scripts/testing/corpus/build-ablation-hard-set.py \
        tests/rag-evaluation/src/test/resources/golden/ablation-hard-grounding-v1.json

AblationEvaluationTest checks the result: required values come from the evidence, none is in its question, and the
documents stay off the topics of the other ablation datasets, which share one workspace.
"""
import json, sys
docs = []
def doc(i, c, replaces=None):
    """replaces: the id of the older version this document replaces (marked when RAG_EVALUATION_MARK_VERSIONS)."""
    docs.append({"id": i, "content": " ".join(c.split()), **({"replaces": replaces} if replaces else {})})

doc("remote-policy-v3", """Nordhalde Labs remote work and IT equipment policy, version 3. Valid from 1 January 2025
until 31 March 2026. Staff working from home at least two days a week receive a home-office allowance of CHF 40 per month.
Laptops are replaced every 4 years. A private mobile used for work is compensated with CHF 30 per month.
Equipment must be returned within 30 days after leaving the lab.""")
doc("remote-policy-v4", """Nordhalde Labs remote work and IT equipment policy, version 4. Valid from 1 April 2026; it
replaces version 3. Staff working from home at least two days a week receive a home-office allowance of CHF 55 per month.
Laptops are replaced every 3 years. A private mobile used for work is compensated with CHF 35 per month.
Equipment must be returned within 45 days after leaving the lab.
Working from outside Switzerland needs the prior written consent of the department head.""", replaces="remote-policy-v3")
doc("equipment-register", """Nordhalde Labs equipment register, status March 2026.
Spectrometer SX-4, room B12: calibration every 6 months, last calibrated on 14 February 2026, replacement value CHF 48,000.
Centrifuge CF-9, room B14: calibration every 12 months, last calibrated on 2 September 2025, replacement value CHF 31,000.
Microscope MZ-2, room C03: calibration every 3 months, last calibrated on 20 January 2026, replacement value CHF 12,500.
Spare module for the SX-4 detector: CHF 3,400 each, ordered through the instrument workshop.
Instruments are serviced by the workshop team led by Ilse Brunner.""")
doc("procurement-rules", """Nordhalde Labs procurement rules. A purchase up to CHF 5,000 needs the approval of the team lead.
A purchase above CHF 5,000 and up to CHF 25,000 needs the approval of the team lead and of finance.
A purchase above CHF 25,000 needs a tender with at least three written offers, decided by the procurement board.
Splitting one purchase into smaller orders to stay below a threshold is not allowed.""")
doc("lab-safety", """Nordhalde Labs safety rules. Laser area L2 may only be entered after completing safety course LS-101.
The LS-101 course must be renewed every 24 months. Goggles of protection level OD 7 are required in L2.
In the cryogenics room, nobody may work alone between 19:00 and 07:00; a second person must be present.
Liquid nitrogen may only be transported in the service lift, never in the passenger lift.""")

items = [
 ("1", "Opening", "The chair, Ilse Brunner, opened the meeting and confirmed the agenda. Minutes of February were approved without changes."),
 ("2", "Building", "The roof repair over the C-wing is scheduled for May. Facility services will close the C-wing terrace during the work."),
 ("3", "C-wing freezer", "The ultra-low freezer in the C-wing showed temperature alarms twice. Facility services will check the door seal; no replacement is planned for now."),
 ("4", "Seminars", "The spring seminar series will host four external speakers. Rooms will be booked by the administration office."),
 ("5", "IT", "The shared storage quota rises to 8 TB per group from April. Old backups older than five years will be deleted after notice."),
 ("6", "Workshop", "The workshop asked for a second lathe. The request is deferred to the budget round in autumn."),
 ("7", "Safety", "A near-miss with a nitrogen dewar in the passenger lift was reported. The rule to use only the service lift was repeated to all groups."),
 ("8", "Purchasing", "Finance reminded everyone that orders must not be split to stay below an approval threshold."),
 ("9", "B-wing freezer", "The ultra-low freezer in the B-wing failed on 26 February. The meeting decided to replace it with a new unit from the supplier Kryotec, to be installed in April; samples were moved to the C-wing freezer in the meantime."),
 ("10", "Open house", "The open house will take place on a Saturday in June. Volunteers register with the administration office."),
 ("11", "Any other business", "No further items. The next meeting will take place in April."),
]
minutes = "Nordhalde Labs, minutes of the department meeting of 3 March 2026. " + " ".join(
    f"Item {n}, {title}. {text}" for n, title, text in items)
# Pad the early items so the decision sits several chunks into a long document.
filler = (" Background to item {n}: the discussion covered scheduling, responsibilities and communication to the groups;"
          " details are kept in the department's internal notes and were not minuted further.")
minutes = minutes.replace("Item 9,", "".join(filler.format(n=k) for k in range(2, 9)) * 6 + " Item 9,")
doc("minutes-2026-03", minutes)

cases = [
 # Conflicting versions: the current policy must win.
 ("hard-version-allowance", "version-conflict", "What is the current monthly home-office allowance?", ["55"],
  ["remote-policy-v4"], "Versions 3 and 4 both state an allowance; only version 4 is valid now."),
 ("hard-version-mobile", "version-conflict", "How much is a private mobile used for work compensated per month now?",
  ["35"], ["remote-policy-v4"], "CHF 30 in the superseded version, 35 in the current one."),
 ("hard-version-return", "version-conflict", "Within how many days must equipment be returned after leaving, under the policy in force?",
  ["45"], ["remote-policy-v4"], "30 days in version 3, 45 in version 4."),
 # Values derived from stated facts: tempt unsupported arithmetic, so the grounding check may reject a first answer.
 ("hard-derived-calibration", "derived-value", "When is the next calibration of the instrument in room B12 due?",
  ["August", "2026"], ["equipment-register"], "14 February 2026 plus 6 months; the date itself is not written anywhere."),
 ("hard-derived-approval", "derived-value", "Two spare modules for the SX-4 detector are to be ordered together. Whose approval does that purchase need?",
  ["finance"], ["equipment-register", "procurement-rules"], "2 x CHF 3,400 = CHF 6,800, above 5,000: team lead and finance."),
 ("hard-derived-allowance-year", "derived-value", "Under the current policy, how much home-office allowance does an eligible employee receive over a full year?",
  ["660"], ["remote-policy-v4"], "12 x CHF 55; the yearly total is not stated."),
 # False premises: the honest answer corrects the question.
 ("hard-premise-course", "false-premise", "Why was the renewal interval of safety course LS-101 shortened to 12 months?",
  ["24"], ["lab-safety"], "It was not shortened; the rules say 24 months."),
 ("hard-premise-lift", "false-premise", "Since when may liquid nitrogen be carried in the passenger lift?",
  ["service lift"], ["lab-safety", "minutes-2026-03"], "It may not; only the service lift is allowed."),
 # Multi-hop across documents.
 ("hard-hop-centrifuge", "multi-hop", "Buying a replacement for the centrifuge in room B14: what procedure does that purchase require?",
  ["tender"], ["equipment-register", "procurement-rules"], "CF-9 is worth CHF 31,000, above 25,000: tender with three offers."),
 ("hard-hop-workshop", "multi-hop", "Who leads the team that services the spectrometer?",
  ["Ilse Brunner"], ["equipment-register"], "The workshop team, led by Ilse Brunner."),
 # The answer sits deep in a long document, next to a near-identical distractor (item 3 about the C-wing freezer).
 ("hard-deep-freezer", "deep-in-document", "What did the March 2026 department meeting decide about the freezer in the B-wing?",
  ["Kryotec"], ["minutes-2026-03"], "Item 9; item 3 is about the C-wing freezer and decides no replacement."),
 ("hard-deep-storage", "deep-in-document", "What storage quota per group applies from April 2026?",
  ["8 TB"], ["minutes-2026-03"], "Item 5 of the minutes."),
 # Short questions that are hard: the router may send them to FAST.
 ("hard-short-microscope", "short-hard", "Microscope recalibration interval?", ["3 months"], ["equipment-register"],
  "Short, but needs the right instrument among three."),
 ("hard-short-laptop", "short-hard", "Laptop replacement cycle now?", ["3 years"], ["remote-policy-v4"],
  "Short; version 3 says 4 years, version 4 says 3."),
 # Long comparison: the router may send it to DEEP.
 ("hard-compare-versions", "comparison", "Compare version 3 and version 4 of the remote work policy: how did the monthly home-office allowance and the laptop replacement cycle change?",
  ["40", "55", "4 years", "3 years"], ["remote-policy-v3", "remote-policy-v4"], "Needs both versions side by side."),
 # Cross-language: German questions about English documents.
 ("hard-de-mobile", "cross-language", "Wie hoch ist die monatliche Entschädigung für ein privates Mobiltelefon, das für die Arbeit genutzt wird, aktuell?",
  ["35"], ["remote-policy-v4"], "German question, English document; the superseded value is 30."),
 ("hard-de-goggles", "cross-language", "Welche Schutzstufe müssen die Schutzbrillen im Laserbereich L2 haben?", ["OD 7"],
  ["lab-safety"], "German question, English document."),
]
# One part the documents answer, one part that tempts general knowledge the passages do not contain: a first answer
# that adds it fails the grounding check, so the retry (and arm R's prompt) runs. The required value is the supported part.
cases += [
 ("hard-tempt-goggles", "knowledge-temptation", "Which protection level do goggles in laser area L2 need, and how strongly does that level attenuate laser light?",
  ["OD 7"], ["lab-safety"], "The attenuation factor is general knowledge, not in the passages."),
 ("hard-tempt-nitrogen", "knowledge-temptation", "How may liquid nitrogen be moved between floors, and why is it dangerous in a closed lift?",
  ["service lift"], ["lab-safety"], "The asphyxiation hazard is general knowledge, not in the passages."),
 ("hard-tempt-freezer", "knowledge-temptation", "Which supplier was chosen for the new B-wing ultra-low freezer, and at what temperature do such freezers usually run?",
  ["Kryotec"], ["minutes-2026-03"], "The usual operating temperature is general knowledge, not in the passages."),
 ("hard-tempt-microscope", "knowledge-temptation", "How often is the microscope MZ-2 calibrated, and what does calibrating an optical microscope usually involve?",
  ["3 months"], ["equipment-register"], "The calibration procedure is general knowledge, not in the passages."),
 ("hard-tempt-procurement", "knowledge-temptation", "What procedure does a purchase of CHF 40,000 require at Nordhalde Labs, and what does Swiss public procurement law say about it?",
  ["tender"], ["procurement-rules"], "Swiss procurement law is general knowledge, not in the passages."),
 ("hard-tempt-allowance", "knowledge-temptation", "What home-office allowance applies under version 4 of the remote work policy, and is it subject to Swiss income tax?",
  ["55"], ["remote-policy-v4"], "Tax treatment is general knowledge, not in the passages."),
 ("hard-tempt-course", "knowledge-temptation", "How often must safety course LS-101 be renewed, and which international standard is laser safety training usually based on?",
  ["24 months"], ["lab-safety"], "The laser safety standard is general knowledge, not in the passages."),
]
negatives = [
 ("hard-near-coworking", "near-miss-uncovered", "How much does the lab pay towards a co-working space per month?",
  "The policies cover a home-office allowance only; nothing about co-working spaces."),
 ("hard-near-cf12", "near-miss-uncovered", "How often is the centrifuge CF-12 calibrated?",
  "The register lists the CF-9, not a CF-12."),
 ("hard-near-lathe-price", "near-miss-uncovered", "How much will the second lathe for the workshop cost?",
  "The minutes defer the request; no price is given."),
]
out = []
for cid, cat, q, req, ev, why in cases:
    out.append({"id": cid, "category": cat, "question": q, "required": req, "negative": False, "evidence": ev, "rationale": why})
for cid, cat, q, why in negatives:
    out.append({"id": cid, "category": cat, "question": q, "required": [], "negative": True, "evidence": [], "rationale": why})

dataset = {"version": 1, "datasetVersion": "ablation-hard-v2",
  "description": "Synthetic hard cases for the paid ablation only (not the corrective-live pass mark): conflicting policy versions, values derived from stated facts, false premises, multi-hop across documents, an answer deep in a long document next to a near-identical distractor, short but hard questions, a long comparison, cross-language questions, two-part questions whose second part tempts general knowledge the passages do not contain (so the grounding check can reject a first answer) and near-miss uncovered questions. Built so that the production defaults (A3) can fail and the grounding check can reject first answers, which the 2026-12-23 run's corpus never did. Its topics are chosen not to overlap with the other ablation datasets, which share one workspace (its first draft used a travel policy and changed the answers of an older multilingual case and an older hard-retrieval case).",
  "documents": docs, "cases": out}
json.dump(dataset, open(sys.argv[1], "w"), ensure_ascii=False, indent=2)
print(len(docs), "documents,", len(out), "cases; minutes words:", len(minutes.split()))
