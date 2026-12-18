// Live progress now lives in each running row of the Library table (see updateRowProgress in files-library.js); this
// keeps the name the page scripts call after every job list.
function renderLiveProgress(jobs) {
  updateRowProgress(jobs);
}
