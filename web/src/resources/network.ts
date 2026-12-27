import { useInfiniteQuery, useMutation, useQueryClient } from '@tanstack/react-query'
import { useRef } from 'react'

const INVENTORY = '/api/inventory/v1/'

interface Page<Item> {
  items: Item[]
  nextCursor: string | null
}

export function useChanged(service = INVENTORY) {
  const client = useQueryClient()
  return () => client.invalidateQueries({ predicate: ({ queryKey: [path] }) => typeof path === 'string' && path.startsWith(service) })
}

export function useMore<Item>(key: readonly unknown[], load: (cursor: string | undefined, signal: AbortSignal) => Promise<Page<Item>>) {
  const { data, ...answer } = useInfiniteQuery<Page<Item>, Error, { pages: Page<Item>[] }, readonly unknown[], string | undefined>({
    queryKey: [...key, 'more'],
    queryFn: ({ pageParam, signal }) => load(pageParam, signal),
    initialPageParam: undefined,
    getNextPageParam: ({ nextCursor }) => nextCursor ?? undefined,
  })
  return { ...answer, items: data?.pages.flatMap(({ items }) => items) }
}

export function useSendOnce<Wanted, Made>(send: (wanted: Wanted, headers: { 'Idempotency-Key': string }) => Promise<Made>, same: (wanted: Wanted) => unknown) {
  const sent = useRef<{ what: unknown; key: string }>(undefined)
  return useMutation({
    mutationFn: (wanted: Wanted) => {
      const what = same(wanted)
      if (sent.current?.what !== what) sent.current = { what, key: crypto.randomUUID() }
      return send(wanted, { 'Idempotency-Key': sent.current?.key ?? '' })
    },
    onSuccess: () => {
      sent.current = undefined
    },
    gcTime: 0,
  })
}
