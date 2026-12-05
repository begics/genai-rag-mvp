// One-screen map of how files become answers. Shared by the how-it-works page and the demo.
// The step texts live here once; pages pass configuration (model names), a path to highlight,
// or numbered markers. Nothing here calls the backend.
(function () {
  const ROWS = [
    {
      id: "indexing",
      title: "Indexing",
      caption: "runs when a file is added",
      steps: [
        {
          id: "upload", name: "Upload", component: () => "Object storage (S3)",
          what: "The server checks your sign-in and workspace, then stores the original file unchanged.",
          wrong: "The file is too large or of an unsupported type, or the storage limit is reached.",
          notice: "The upload reports an error; the storage bar shows current usage and limits."
        },
        {
          id: "scan", name: "Virus scan", component: () => "ClamAV",
          what: "The uploaded original is scanned before any parser reads it.",
          wrong: "A detection, or a scanner that is not reachable, blocks the file. Processing stops on purpose.",
          notice: "The file fails at the scan stage on the Files page."
        },
        {
          id: "extract", name: "Extract text",
          component: info => info ? `Docling · ${info.transcriptionService}` : "Docling · transcription",
          what: "Text is read from documents; supported audio and video are transcribed.",
          wrong: "A scanned or image-only file yields no text. Transcription may not be configured.",
          notice: "The file details say that no text is available, or the job fails at this stage."
        },
        {
          id: "screen", name: "Screen", component: info => info ? screeningModel(info) : "Screening model",
          what: "The configured screening service looks for concrete indicators, such as payment redirection "
            + "or credential requests, and checks quoted evidence against the text.",
          wrong: "Screening may be unavailable. Flags are cues for a reviewer, not a verdict; no findings do not prove a file is safe.",
          notice: "The file moves to Needs review, with or without findings."
        },
        {
          id: "review", name: "Review", component: () => "Workspace owner",
          what: "A person reads the screening result and approves, rejects or stops the file. "
            + "Nothing becomes searchable without approval.",
          wrong: "Files wait here until someone acts. Approving without reading defeats the step.",
          notice: "The Needs review count on the Files page."
        },
        {
          id: "chunk", name: "Chunk", component: () => "Token limit and overlap",
          what: "Approved text is split into overlapping passages of a configured size.",
          wrong: "A changed chunk size does not apply to files already indexed until they are processed again.",
          notice: "The chunk count shown for each file."
        },
        {
          id: "embed", name: "Embed",
          component: info => info ? `${info.embeddingModel} · ${info.embeddingDimensions} dimensions` : "Embedding model",
          what: "Each passage is turned into a vector. The model returns numbers, not text.",
          wrong: "The provider fails or limits requests. Changing the model's dimensions needs a database "
            + "migration and new vectors for every passage.",
          notice: "The job fails at the embedding stage."
        },
        {
          id: "index", name: "Index", component: () => "PostgreSQL · full text and pgvector",
          what: "Passages, vectors and a full-text index are stored. The original stays in object storage.",
          wrong: "The index limit is reached.",
          notice: "The file shows as Searchable; the index bar shows the limit."
        }
      ]
    },
    {
      id: "answering",
      title: "Answering",
      caption: "runs for every question",
      steps: [
        {
          id: "access", name: "Sign-in and workspace", component: () => "Keycloak · Spring Security",
          what: "Every request is checked on the server: who you are and whether you belong to the workspace.",
          wrong: "The session has expired, or you are not a member of the workspace.",
          notice: "You are asked to sign in, or the request is refused."
        },
        {
          id: "plan", name: "Plan (agent only)", optional: true,
          component: info => info ? info.agentPlanner : "Planner model",
          what: "In agent mode a planner proposes a few focused searches. It sees the question and the file "
            + "list, not the file contents. The server validates the plan and runs only read-only tools.",
          wrong: "The plan misses part of the question, so the evidence is incomplete.",
          notice: "The plan and each tool result are shown with the answer."
        },
        {
          id: "search", name: "Search",
          component: info => info ? `${info.embeddingModel} · full text and vector` : "Full text and vector search",
          what: "The question is searched in this workspace only, by wording and by meaning; both result lists are merged.",
          wrong: "Nothing relevant is indexed or approved yet, so there is no evidence to answer from.",
          notice: "The answer says nothing was found and lists no sources."
        },
        {
          id: "rerank", name: "Rerank", component: info => info ? info.rerankModel : "Reranking model",
          what: "The configured reranker orders candidate passages by relevance. The workspace's configured result limit controls the context size.",
          wrong: "The passage that holds the fact is ranked out.",
          notice: "The sources under the answer do not contain the fact you asked for."
        },
        {
          id: "answer", name: "Answer", component: info => info ? info.chatModel : "Answer model",
          what: "The answer model reads the question and the selected passages and writes a draft.",
          wrong: "The draft is wrong or adds claims, or the provider fails or limits requests.",
          notice: "An error with a reference, or an answer you mark as unhelpful."
        },
        {
          id: "check", name: "Grounding check",
          component: info => info ? groundingModel(info) : "Grounding checker",
          what: "A separate check asks whether every claim in the draft is supported by the passages. "
            + "An unsupported draft is replaced by a refusal.",
          wrong: "A correct answer can be withheld. The check tests support, not whether the answer addresses "
            + "the question, so a supported but off-topic answer can pass.",
          notice: "Answers that say the evidence could not be verified."
        },
        {
          id: "respond", name: "Answer and sources", component: () => "Browser",
          what: "You get the answer with the passages it was based on, and can rate it.",
          wrong: "A cited passage is a lead to check, not proof.",
          notice: "You can submit feedback. A diagnostic reference is included when one is available."
        }
      ]
    }
  ];

  function screeningModel(info) {
    if (info.provider === "Infomaniak AI") return info.agentPlanner;
    if (info.provider === "Local Ollama") return info.chatModel;
    return "Unavailable in offline mode";
  }

  function groundingModel(info) {
    return info.provider === "Offline demo mode" ? "Deterministic local check" : info.chatModel;
  }

  function element(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined) node.textContent = text;
    return node;
  }

  // options.info: pipeline information or null. options.path: {stepId: "12 ms"} highlights one
  // answer. options.markers: {stepId: number} draws numbered incident markers.
  function mount(root, options) {
    const settings = options || {};
    const buttons = new Map();
    const components = new Map();
    root.textContent = "";
    root.classList.add("how-map");
    const rows = element("div", "how-map-rows");
    const panel = element("section", "how-map-panel");
    panel.setAttribute("aria-live", "polite");
    panel.id = (root.id || "how-map") + "-panel";

    ROWS.forEach(row => {
      const section = element("section", "how-map-row");
      const heading = element("h2", "how-map-row-title", row.title);
      heading.id = `${panel.id}-${row.id}`;
      heading.append(" ", element("span", "how-map-row-caption", row.caption));
      const list = element("ol", "how-map-steps");
      list.setAttribute("aria-labelledby", heading.id);
      row.steps.forEach(step => {
        const item = element("li", "how-map-step");
        item.dataset.step = step.id;
        if (step.optional) item.classList.add("is-optional");
        const button = element("button", "how-map-button");
        button.type = "button";
        button.setAttribute("aria-expanded", "false");
        button.append(element("span", "how-map-name", step.name));
        const component = element("span", "how-map-component");
        button.append(component);
        components.set(step.id, { node: component, step });
        const inline = element("div", "how-map-inline");
        inline.id = `${panel.id}-${step.id}`;
        button.setAttribute("aria-controls", `${panel.id} ${inline.id}`);
        appendDetail(inline, step);
        item.append(button, inline);
        button.addEventListener("click", () => select(step, row));
        buttons.set(step.id, button);
        list.append(item);
      });
      section.append(heading, list);
      rows.append(section);
    });
    root.append(rows, panel);

    function appendDetail(target, step) {
      [["What happens", step.what], ["What can go wrong", step.wrong], ["How you notice", step.notice]]
        .forEach(([label, text]) => {
          const line = element("p", "how-map-detail");
          line.append(element("strong", null, label + ": "), text);
          target.append(line);
        });
    }

    function select(step, row) {
      buttons.forEach((button, id) => {
        const active = id === step.id;
        button.setAttribute("aria-expanded", String(active));
        button.parentElement.classList.toggle("is-selected", active);
      });
      panel.textContent = "";
      const title = element("h3", "how-map-panel-title", `${row.title} · ${step.name}`);
      const component = element("p", "how-map-panel-component", components.get(step.id).node.textContent);
      panel.append(title, component);
      appendDetail(panel, step);
    }

    function setInfo(info) {
      components.forEach(({ node, step }) => { node.textContent = step.component(info || null); });
      const selected = [...buttons.entries()].find(([, button]) => button.getAttribute("aria-expanded") === "true");
      if (selected) {
        panel.querySelector(".how-map-panel-component").textContent = components.get(selected[0]).node.textContent;
      }
    }

    function setPath(path) {
      buttons.forEach((button, id) => {
        const item = button.parentElement;
        item.querySelectorAll(".how-map-time").forEach(node => node.remove());
        item.classList.toggle("is-on-path", Boolean(path) && id in path);
        item.classList.toggle("is-skipped", Boolean(path) && !(id in path) && !settings.unobservedAreUnknown);
        if (path && path[id]) button.append(element("span", "how-map-time", path[id]));
      });
    }

    function setMarkers(markers, showEmpty = false) {
      buttons.forEach((button, id) => {
        button.querySelectorAll(".how-map-marker").forEach(node => node.remove());
        if (markers && markers[id] !== undefined) {
          const marker = element("span", "how-map-marker", String(markers[id]));
          marker.setAttribute("role", "img");
          marker.setAttribute("aria-label", `Item ${markers[id]}`);
          button.prepend(marker);
        } else if (showEmpty) {
          const marker = element("span", "how-map-marker is-empty");
          marker.setAttribute("role", "img");
          marker.setAttribute("aria-label", "No linked item in current results");
          button.prepend(marker);
        }
      });
    }

    setInfo(settings.info);
    setPath(settings.path);
    setMarkers(settings.markers);
    const first = ROWS[1].steps[0];
    select(settings.selected ? findStep(settings.selected).step : first,
      settings.selected ? findStep(settings.selected).row : ROWS[1]);
    return { setInfo, setPath, setMarkers, select: id => { const found = findStep(id); select(found.step, found.row); } };
  }

  function findStep(id) {
    for (const row of ROWS) {
      const step = row.steps.find(candidate => candidate.id === id);
      if (step) return { step, row };
    }
    throw new Error("Unknown map step: " + id);
  }

  window.HowMap = { mount, stepIds: () => ROWS.flatMap(row => row.steps.map(step => step.id)) };
})();
