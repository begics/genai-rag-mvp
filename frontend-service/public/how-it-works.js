// The guide has no application logic, but its header must show the same session state as the
// other pages: account name and Sign out when signed in, Files and Operations for full access.
(() => {
  const loginLink = document.getElementById("login-link");
  const logoutButton = document.getElementById("logout-button");
  const accountName = document.getElementById("account-name");
  const status = document.getElementById("account-status");

  async function showAccount() {
    const response = await window.RagApi.request("/api/me", { headers: { Accept: "application/json" } });
    // Signed out (401) or anything unexpected: keep the static "Sign in" header.
    if (!response.ok) return;
    const account = await response.json();
    accountName.textContent = account.displayName || account.subject;
    accountName.title = accountName.textContent;
    loginLink.hidden = true;
    logoutButton.hidden = false;
    document.querySelectorAll("[data-signed-in]").forEach(link => { link.hidden = false; });
    if (Array.isArray(account.authorities) && account.authorities.includes("ROLE_FULL_ACCESS")) {
      document.querySelectorAll("[data-full-access]").forEach(link => { link.hidden = false; });
    }
  }

  logoutButton.addEventListener("click", async () => {
    try {
      const response = await window.RagApi.request("/logout", {
        method: "POST", headers: { Accept: "application/json" }
      });
      if (!response.ok) await window.RagApi.responseJson(response);
      const destination = response.headers.get("X-Logout-Location");
      if (!destination) throw new Error("Logout response did not include the identity-provider destination.");
      window.location.assign(destination);
    } catch (error) {
      status.textContent = `Logout failed: ${error.message}`;
    }
  });

  showAccount().catch(() => {});
})();
