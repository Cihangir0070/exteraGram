# Single source for the Montengram mountain logo (108x108 adaptive-icon grid; safe zone 18..90)
BG_TOP, BG_BOTTOM = "#0E2A47", "#1F5A92"
PATHS = [
    ("#6FA8DC", "M18,80 L42,47 L52,59 L60,51 L90,80 Z"),          # far range
    ("#C9DDF1", "M28,80 L55,33 L82,80 Z"),                        # main peak (lit side)
    ("#9FC0E2", "M55,33 L82,80 L61,80 L64,64 L58,55 Z"),          # main peak (shadow side)
    ("#FFFFFF", "M55,33 L63.5,47.5 L59.5,45.5 L56,50 L52.5,45 L48,48.5 Z"),  # snow cap
    ("#FFFFFF", "M42,47 L46.6,53.3 L44,52 L41.5,54 L39.5,51.2 Z"),           # snow on far peak
]
def svg(size, rounded=False, monochrome=False):
    inner = "".join(f'<path fill="{"#FFFFFF" if monochrome else c}" d="{d}"/>' for c, d in PATHS)
    if monochrome:
        return f'<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}" viewBox="0 0 108 108">{inner}</svg>'
    clip = '<clipPath id="c"><circle cx="54" cy="54" r="54"/></clipPath>' if rounded else '<clipPath id="c"><rect width="108" height="108" rx="24"/></clipPath>'
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}" viewBox="0 0 108 108"><defs>'
            f'<linearGradient id="g" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="{BG_TOP}"/><stop offset="1" stop-color="{BG_BOTTOM}"/></linearGradient>{clip}</defs>'
            f'<g clip-path="url(#c)"><rect width="108" height="108" fill="url(#g)"/>'
            f'<g transform="translate(54 54) scale(1.18) translate(-54 -54)">{inner}</g></g></svg>')
