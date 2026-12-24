addEventListener('DOMContentLoaded', () => {
  const name = document.getElementById('kc-attempted-username')
  const label = document.querySelector('label[for="username"]')
  if (name && label) name.setAttribute('aria-label', label.textContent.trim())
})
