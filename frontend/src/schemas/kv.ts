import { z } from 'zod'

export const putRequestSchema = z.object({
  value: z.string(),
})

/** Matches KvValueResponse. */
export const kvValueResponseSchema = z.object({
  key: z.string(),
  value: z.string(),
})

/** Matches KvWriteResponse for PUT and DELETE. */
export const kvWriteResponseSchema = z.object({
  index: z.number().int().min(1),
  term: z.number().int().nonnegative(),
})

/** Lenient error-body parser. Spring default errors can have a different shape. */
export const apiErrorSchema = z.object({
  error: z.string().optional(),
  leaderId: z.number().int().optional(),
  key: z.string().optional(),
  status: z.number().int().optional(),
  message: z.string().optional(),
})

// Must match KvController.MAX_KEY_LENGTH and KvController.MAX_VALUE_LENGTH.
export const MAX_KEY_LENGTH = 256
export const MAX_VALUE_LENGTH = 8192

/** Client-side form rules matched to the backend validation limits. */
export const kvFormSchema = z.object({
  key: z
    .string()
    .trim()
    .min(1, 'Enter a key first.')
    .max(MAX_KEY_LENGTH, `Key must be at most ${MAX_KEY_LENGTH} characters.`)
    .refine((value) => !value.includes('/'), 'Keys cannot contain "/".'),
  value: z
    .string()
    .max(MAX_VALUE_LENGTH, `Value must be at most ${MAX_VALUE_LENGTH} characters.`),
  nodeId: z.number().int().positive(),
  consistent: z.boolean(),
})

export type KvFormValues = z.infer<typeof kvFormSchema>
