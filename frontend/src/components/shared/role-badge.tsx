import { Badge } from '@/components/ui/badge'
import type { Role } from '@/types/api'
import { cn } from '@/lib/utils'

const roleStyles: Record<Role, string> = {
  LEADER: 'border-success/30 bg-success/10 text-success',
  FOLLOWER: 'border-info/30 bg-info/10 text-info',
  CANDIDATE: 'border-warning/30 bg-warning/10 text-warning',
}

const dotStyles: Record<Role, string> = {
  LEADER: 'bg-success',
  FOLLOWER: 'bg-info',
  CANDIDATE: 'bg-warning',
}

export function RoleBadge({ role }: { role: Role }) {
  return (
    <Badge
      variant="outline"
      className={cn(
        'gap-1.5 rounded-full px-2 py-0.5 font-mono text-[10px] font-semibold uppercase tracking-wider',
        roleStyles[role],
      )}
    >
      <span
        className={cn('size-1.5 rounded-full', dotStyles[role])}
        aria-hidden="true"
      />
      {role}
    </Badge>
  )
}

export function UnreachableBadge() {
  return (
    <Badge
      variant="outline"
      className="gap-1.5 rounded-full border-border bg-muted/50 px-2 py-0.5 font-mono text-[10px] font-semibold uppercase tracking-wider text-muted-foreground"
    >
      <span
        className="size-1.5 rounded-full bg-muted-foreground/60"
        aria-hidden="true"
      />
      Unreachable
    </Badge>
  )
}
