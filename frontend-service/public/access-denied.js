document.getElementById("logout-button").addEventListener("click", async () => {
  try {
    const response = await window.RagApi.request("/logout", {
      method: "POST", headers: { Accept: "application/json" }
    });
    if (!response.ok) await window.RagApi.responseJson(response);
    const destination = response.headers.get("X-Logout-Location");
    if (!destination) throw new Error("Logout response did not include the identity-provider destination.");
    window.location.assign(destination);
  } catch (error) {
    document.getElementById("logout-status").textContent = `Logout failed: ${error.message}`;
  }
});
