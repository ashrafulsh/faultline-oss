export const leave = {
  to: (address: string) => {
    location.assign(address)
  },
  again: () => {
    location.reload()
  },
}

export function loginAddress(page: string) {
  return `/login?returnTo=${encodeURIComponent(page)}`
}
