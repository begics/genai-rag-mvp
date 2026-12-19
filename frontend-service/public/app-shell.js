// The Next client's side navigation: area labels, the current page, the phone menu, and the recent questions kept by
// recent-questions.js. A recent question is only filled into the question box; it is never sent from here.
(() => {
  const labels = new Map([
    ["/assistant", "Ask"],
    ["/files", "Library"],
    ["/ops", "Admin"],
    ["/how-it-works", "How it works"]
  ]);
  const currentPath = window.location.pathname === "/" ? "/assistant" : window.location.pathname;
  const onAsk = currentPath === "/assistant";
  const pendingQuestionKey = "rag-pending-question";

  document.querySelectorAll(".app-nav a[href], .rail-foot a[href]").forEach((link) => {
    const path = new URL(link.href, window.location.href).pathname;
    const label = labels.get(path);
    if (!label) return;
    link.textContent = label;
    if (path === currentPath) {
      link.setAttribute("aria-current", "page");
    } else {
      link.removeAttribute("aria-current");
    }
  });

  const header = document.querySelector("header.topbar");
  const menu = document.getElementById("rail-menu");
  const body = document.getElementById("app-rail-body");
  if (!header || !body) return;

  function setOpen(open) {
    header.classList.toggle("is-open", open);
    menu?.setAttribute("aria-expanded", String(open));
  }
  menu?.addEventListener("click", () => setOpen(menu.getAttribute("aria-expanded") !== "true"));
  document.addEventListener("keydown", (event) => {
    if (event.key === "Escape" && menu?.getAttribute("aria-expanded") === "true") {
      setOpen(false);
      menu.focus();
    }
  });

  // A page lists its own sections under its link when they are marked with data-section-label (Admin does).
  const sections = [...document.querySelectorAll("main [data-section-label]")];
  const currentLink = body.querySelector(".app-nav a[aria-current='page']");
  if (sections.length && currentLink) {
    const nav = document.createElement("nav");
    nav.className = "rail-sections";
    nav.setAttribute("aria-label", `${currentLink.textContent} sections`);
    const list = document.createElement("ul");
    for (const section of sections) {
      const item = document.createElement("li");
      const link = document.createElement("a");
      link.href = `#${section.id}`;
      link.textContent = section.dataset.sectionLabel;
      link.addEventListener("click", () => setOpen(false));
      item.append(link);
      list.append(item);
    }
    nav.append(list);
    // Under the whole list of areas (not inside it), so the area links stay exactly Ask, Library and Admin.
    currentLink.closest(".app-nav").after(nav);
  }

  function questionBox() {
    return document.getElementById("question");
  }

  function fillQuestion(text) {
    const box = questionBox();
    if (onAsk && box) {
      box.value = text;
      box.dispatchEvent(new Event("input", { bubbles: true }));
      box.focus();
      setOpen(false);
      return;
    }
    try {
      sessionStorage.setItem(pendingQuestionKey, text);
    } catch {
      // Without session storage the question cannot travel; Ask still opens.
    }
    window.location.assign("/assistant");
  }

  // Recent questions: built once, then refreshed when Ask remembers one, the workspace changes or another tab writes.
  const recent = document.createElement("section");
  recent.className = "rail-recent";
  recent.setAttribute("aria-labelledby", "rail-recent-heading");
  // Not a heading: the navigation comes before the page's h1, and a heading there would break the heading order.
  const heading = document.createElement("p");
  heading.id = "rail-recent-heading";
  heading.className = "rail-heading";
  heading.textContent = "Recent questions";
  const newQuestion = document.createElement("a");
  newQuestion.className = "rail-new";
  newQuestion.href = "/assistant";
  newQuestion.textContent = "New question";
  newQuestion.addEventListener("click", (event) => {
    const box = questionBox();
    if (!onAsk || !box) return;
    event.preventDefault();
    box.value = "";
    box.dispatchEvent(new Event("input", { bubbles: true }));
    box.focus();
    setOpen(false);
  });
  const list = document.createElement("ol");
  list.className = "rail-questions";
  const empty = document.createElement("p");
  empty.className = "rail-empty";
  empty.textContent = "No questions yet";
  const clear = document.createElement("button");
  clear.type = "button";
  clear.className = "rail-clear";
  clear.textContent = "Clear history";
  recent.append(heading, newQuestion, list, empty, clear);
  body.insertBefore(recent, body.querySelector(".rail-foot"));

  function workspaceId() {
    try {
      return sessionStorage.getItem("rag-workspace-id");
    } catch {
      return null;
    }
  }

  function render() {
    if (typeof RecentQuestions === "undefined") return;
    const questions = RecentQuestions.list(workspaceId());
    list.replaceChildren(...questions.map((text) => {
      const item = document.createElement("li");
      const button = document.createElement("button");
      button.type = "button";
      button.className = "rail-question";
      button.textContent = text;
      button.title = text;
      button.addEventListener("click", () => fillQuestion(text));
      item.append(button);
      return item;
    }));
    empty.hidden = questions.length > 0;
    clear.hidden = questions.length === 0;
  }

  clear.addEventListener("click", () => {
    RecentQuestions.clear(workspaceId());
    render();
    newQuestion.focus();
  });

  // Questions belong to the person signed in; signed out, the section is not shown.
  const logout = document.getElementById("logout-button");
  function showForSignedIn() {
    recent.hidden = Boolean(logout?.hidden);
  }
  if (logout) new MutationObserver(showForSignedIn).observe(logout, { attributes: true, attributeFilter: ["hidden"] });
  showForSignedIn();

  window.addEventListener("rag-recent-questions", render);
  window.addEventListener("rag:workspace-ready", render);
  // Each workspace has its own history; the page stores the new choice first, so render after it.
  document.addEventListener("change", (event) => {
    if (event.target?.id === "workspace-select") window.setTimeout(render);
  });
  window.addEventListener("storage", (event) => {
    if (!event.key || event.key.startsWith("rag-recent-questions:")) render();
  });
  render();
})();
