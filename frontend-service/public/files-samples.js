// Files page: three short, invented documents to try the app with. They are ordinary uploads in the current workspace:
// screened, approved by the person and deletable like any other file.

const sampleDocuments = [
  ["sample-travel-expenses.md", `# Travel expenses at Alpenrad AG (invented example)

Valid from 1 January 2026.

## Trains and cars
Employees travel by train in second class. First class is paid for journeys of more than two hours.
A private car is paid at CHF 0.70 per kilometre when no train arrives before 08:00.

## Meals and hotels
Lunch is paid up to CHF 25 and dinner up to CHF 40. A hotel night is paid up to CHF 190, breakfast included.

## Claiming
Send receipts to finance within 30 days. Claims above CHF 1,000 need the approval of the team lead before the journey.
`],
  ["sample-holiday-rules.md", `# Holiday rules at Alpenrad AG (invented example)

Every employee has 25 days of holiday a year; from the age of 50 it is 30 days.
At least two weeks must be taken in one block. Up to five unused days can be moved to the next year and must be taken
by 31 March. Requests of more than three days are sent to the team lead four weeks in advance.
`],
  ["sample-bike-service.md", `# Bike service guide (invented example)

The Alpenrad City has a warranty of three years; the battery has a warranty of two years or 500 charging cycles.
The first service is free within 90 days after the purchase. After that a service costs CHF 120 and is recommended
every 2,000 kilometres. Store the battery between 10 and 20 degrees and charge it to 60 percent before the winter.
`]
];

async function addSampleFiles() {
  if (isUploading || !activeWorkspaceId || !isAuthenticated) return;
  const button = document.getElementById("add-samples");
  const workspaceId = activeWorkspaceId;
  const form = new FormData();
  for (const [name, text] of sampleDocuments) {
    form.append("files", new File([text], name, { type: "text/markdown" }));
    form.append("relativePaths", "");
  }
  isUploading = true;
  button.disabled = true;
  renderUploadQueue();
  showNotice("Adding three sample files…");
  let stored;
  try {
    stored = await apiRequest("/api/uploads/batch", {
      method: "POST", headers: { "Idempotency-Key": crypto.randomUUID() }, body: form
    });
  } catch (error) {
    handleActionError(error);
    return;
  } finally {
    isUploading = false;
    button.disabled = false;
    renderUploadQueue();
  }
  await refreshData();
  if (pageStatus.classList.contains("error")) return;
  const added = (Array.isArray(stored) ? stored : []).filter(upload => upload?.key && !upload.duplicateOf);
  await screenAddedFiles(added, workspaceId,
    "Three sample files added. After you approve them, try asking: “How long is the battery warranty?”");
}
