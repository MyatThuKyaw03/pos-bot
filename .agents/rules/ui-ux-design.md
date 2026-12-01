# Enterprise SaaS Design System & UI/UX Standards

## Core Aesthetic & Philosophy
- **Style:** Clean, minimal, high-density enterprise B2B SaaS (similar to Stripe Dashboard or Vercel).
- **Color Palette:** Strictly neutral slate/zinc base (`bg-slate-50` or `bg-zinc-900`), crisp borders (`border-slate-200`), primary actions in solid slate/indigo (`bg-slate-900 text-white hover:bg-slate-800`), and muted text (`text-slate-500`). Avoid flashy, saturated primary colors.
- **Typography:** Inter or system sans-serif, clear font-weight hierarchy (`font-medium` for table headers, `font-semibold` for card titles, `text-xs` for metadata badges).
- **Feedback & States:** Interactive elements must have subtle hover states (`transition-colors duration-150`), loading spinners on buttons during async requests, and inline error/success toast banners.
