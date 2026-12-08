# LITRES-003A — native catalog contract

The website login and library navigation passed on the physical phone.
The separate Foundation API request was refused. Website login must
not be treated as authorization to use another API.

This stage implements and tests the native BookProvider search adapter,
using the documented r_search_arts request and response shape. It does
not issue real requests, use the website cookies, embed app keys or
enable downloads. The runtime module remains inactive for native search
until an authorized transport is available.

Documentation:
- https://docs.litres.ru/public/6424300.html
- https://docs.litres.ru/public/6424374.html
- https://docs.litres.ru/public/6424296.html

PDF is not automatically classified as a comic. Purchase/subscription
and catalog metadata are not treated as export entitlement. The adapter
supports only read-only metadata; a separate authorized acquisition
implementation is required.

No version bump: no live user-facing feature changes in this stage.
