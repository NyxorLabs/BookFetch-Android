# SEARCH-UI-004 — alpha.53

Remove the combined Books and comics chip from unified search. Books and Comics are independent categories. Yandex keeps the verified TEXTBOOK and COMICBOOK server requests. LitRes has a verified combined text_book transport only, so the two categories are declared local projections over that narrower server category. Every fetched page is retained, original cursors and filters are preserved, no combined server total is shown as a precise category total. An empty projected page can have a next page; the UI explains this and offers paging. No speculative native comic type or new API endpoint. Books and serials remains a separate supported aggregate. Person, author and narrator role normalization is deferred to a separate task. No export or permission changes.

Tests: mapping and filter preservation, independent source paging, projected totals, narrow viewport and separate selection. Live device validation pending.
