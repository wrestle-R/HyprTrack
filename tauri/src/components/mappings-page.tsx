import * as React from "react"
import {
  Add01Icon,
  Delete02Icon,
  RestoreBinIcon,
} from "@hugeicons/core-free-icons"
import { HugeiconsIcon } from "@hugeicons/react"

import {
  cloneDefaultMappingRules,
  prioritizeMappingRules,
  validateMappingRules,
  type MappingRule,
} from "../lib/mappings"
import { useEditorDraft, type EditorDraft } from "./editor-draft"
import "./editor-pages.css"

type MappingsPageProps = {
  ref?: React.Ref<EditorDraft>
  rules: MappingRule[]
  onSave: (rules: MappingRule[]) => void
}

function createMappingRule(): MappingRule {
  return {
    id:
      globalThis.crypto?.randomUUID?.() ??
      `mapping-${Date.now()}-${Math.random().toString(16).slice(2)}`,
    matchText: "",
    displayLabel: "",
    enabled: true,
    isDefault: false,
  }
}

function MappingField({ label, value, hint, example, error, submitted, onChange }: {
  label: string
  value: string
  hint: string
  example: string
  error?: string
  submitted: boolean
  onChange: (value: string) => void
}) {
  const id = React.useId()
  const edited = React.useRef(false)
  const [touched, setTouched] = React.useState(false)
  const message = (submitted || touched) && error

  return (
    <div className="mapping-field">
      <label htmlFor={id}>{label}</label>
      <input
        id={id}
        className={message ? "input invalid" : "input"}
        value={value}
        required
        placeholder={example}
        aria-invalid={Boolean(message)}
        aria-describedby={message ? `${id}-error` : !value ? `${id}-hint` : undefined}
        onChange={(event) => {
          edited.current = true
          onChange(event.currentTarget.value)
        }}
        onBlur={() => {
          if (edited.current) setTouched(true)
        }}
      />
      {message && <span className="field-error" id={`${id}-error`}>{message}</span>}
      {!message && !value && <span className="mapping-hint" id={`${id}-hint`}>{hint}</span>}
    </div>
  )
}

export function MappingsPage({ rules, onSave, ref }: MappingsPageProps) {
  const [submitted, setSubmitted] = React.useState(false)
  const [focusTarget, setFocusTarget] = React.useState<"new" | "invalid" | null>(null)
  const list = React.useRef<HTMLDivElement>(null)
  const original = React.useMemo(() => prioritizeMappingRules(rules), [rules])
  const { draft: draftRules, edit, save, message, feedback, saved } = useEditorDraft(original, onSave, ref, () => {
    setSubmitted(hasErrors)
    if (hasErrors) setFocusTarget("invalid")
    return !hasErrors
  })
  const errors = validateMappingRules(draftRules)
  const hasErrors = Object.keys(errors).length > 0
  // The validator flags later duplicates. Also show the error beside a new
  // custom rule when it conflicts with a built-in rule further down the list.
  const matchErrors = new Map<string, string>()
  for (const rule of draftRules) {
    const message = errors[rule.id]?.matchText
    if (message) matchErrors.set(rule.matchText.trim().toLocaleLowerCase(), message)
  }

  React.useLayoutEffect(() => {
    if (!focusTarget) return
    const selector = focusTarget === "new" ? "input" : 'input[aria-invalid="true"]'
    const input = list.current?.querySelector<HTMLInputElement>(selector)
    input?.focus({ preventScroll: true })
    const target = focusTarget === "new" ? input?.closest(".mapping-row") : input
    target?.scrollIntoView?.({ block: "nearest" })
    setFocusTarget(null)
  }, [focusTarget])

  function updateRule(id: string, update: Partial<MappingRule>) {
    edit(draftRules.map((rule) => (rule.id === id ? { ...rule, ...update } : rule)))
  }

  return (
    <div className="page-stack mappings-page">
      <section className="panel editor-intro">
        <p>
          Custom rules match window titles before built-in rules.
          Labels change how activity appears, leaving recorded titles intact.
        </p>
        <div className="editor-actions">
          <button
            className="button secondary header-button"
            type="button"
            onClick={() => {
              setSubmitted(false)
              edit(cloneDefaultMappingRules())
            }}
          >
            <HugeiconsIcon icon={RestoreBinIcon} strokeWidth={1.8} />
            Restore defaults
          </button>
          <button
            className="button primary header-button"
            type="button"
            onClick={() => {
              const rule = createMappingRule()
              setSubmitted(false)
              edit([rule, ...draftRules])
              setFocusTarget("new")
            }}
          >
            <HugeiconsIcon icon={Add01Icon} strokeWidth={1.8} />
            Add mapping
          </button>
        </div>
      </section>

      <form className="panel editor-panel" noValidate onSubmit={event => { event.preventDefault(); save() }}>
        <div className="editor-table-heading mapping-grid">
          <span>Match text</span>
          <span>Display label</span>
          <span>Status</span>
          <span className="sr-only">Actions</span>
        </div>
        <div className="editor-list" ref={list}>
          {draftRules.map((rule) => (
            <div className="mapping-row mapping-grid" key={rule.id}>
              <MappingField
                label="Match text"
                value={rule.matchText}
                hint="Text in the original title"
                example="e.g. Notes"
                error={matchErrors.get(rule.matchText.trim().toLocaleLowerCase())}
                submitted={submitted}
                onChange={(matchText) => updateRule(rule.id, { matchText })}
              />
              <MappingField
                label="Display label"
                value={rule.displayLabel}
                hint="Name shown in reports"
                example="e.g. Work"
                error={errors[rule.id]?.displayLabel}
                submitted={submitted}
                onChange={(displayLabel) => updateRule(rule.id, { displayLabel })}
              />
              <div className="mapping-status">
                <label className="switch compact">
                  <input
                    type="checkbox"
                    checked={rule.enabled}
                    aria-label={`Enable ${rule.displayLabel || "mapping"}`}
                    onChange={(event) =>
                      updateRule(rule.id, {
                        enabled: event.currentTarget.checked,
                      })
                    }
                  />
                  <span />
                </label>
                <span className={`rule-kind ${rule.isDefault ? "" : "custom"}`}>
                  {rule.isDefault ? "Built-in" : "Custom"}
                </span>
              </div>
              <button
                className="button icon-button danger-button"
                type="button"
                aria-label={`Delete ${rule.displayLabel || "mapping"}`}
                onClick={() => {
                  edit(draftRules.filter((candidate) => candidate.id !== rule.id))
                }}
              >
                <HugeiconsIcon icon={Delete02Icon} strokeWidth={1.8} />
              </button>
            </div>
          ))}
        </div>
        <div className={`editor-footer${message || saved ? " has-changes" : ""}`}>
          <p ref={feedback} tabIndex={-1} aria-live="polite">
            {submitted && hasErrors
              ? "Check the highlighted fields."
              : message ?? (saved ? "Mappings saved." : `${draftRules.length} mapping rules`)}
          </p>
          <button className="button primary" type="submit">
            Save mappings
          </button>
        </div>
      </form>
    </div>
  )
}
