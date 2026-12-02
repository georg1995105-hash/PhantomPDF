# Smoke test
Install the candidate APK on a phone or tablet running Android 6 or newer. The sample.pdf is a deterministic three-page PDF for testing; page 2 contains PHANTOM-NEEDLE.
1. Open the app and confirm recent files is empty on fresh install.
2. Open sample.pdf using the system file picker. Verify pages 1–3 and scroll.
3. Search PHANTOM-NEEDLE. Confirm page 2 is returned and navigation works.
4. Bookmark page 3, go back, reopen and verify last page and bookmark are retained.
5. Check pinch and double-tap zoom. Long-press text, resize selection handles and copy it. Test portrait and landscape.
6. Choose each theme and restart the app. Confirm theme persists.
7. From Files, select "Open with Phantom PDF". Verify import works.
8. Enable airplane mode and repeat reading/search. No network permission is requested.
9. Remove the document in the app. Verify the original file remains in Downloads.
10. Try a truncated file and a password-protected PDF. Verify an error, not a crash.
