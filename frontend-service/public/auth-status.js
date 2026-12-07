(() => {
  const url = new URL(window.location.href);
  if (url.searchParams.get("login") !== "failed") return;

  const returnTo = new Map([
    ["/", "how-it-works"],
    ["/assistant", "assistant"],
    ["/files", "files"],
    ["/ops", "ops"],
    ["/how-it-works", "how-it-works"]
  ]).get(window.location.pathname) || "assistant";
  const notice = document.createElement("p");
  notice.setAttribute("role", "alert");
  notice.append(document.createTextNode("Sign-in could not be completed. "));
  const retry = document.createElement("a");
  retry.href = `/sign-in?returnTo=${returnTo}`;
  retry.textContent = "Try signing in again";
  notice.append(retry);
  document.querySelector("main")?.prepend(notice);

  url.searchParams.delete("login");
  window.history.replaceState({}, "", url);
})();
