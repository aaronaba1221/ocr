# Flags for bit-identical native .so across checkout paths. Included via CMAKE_PROJECT_INCLUDE from
# this module's build.gradle.kts; the Tesseract4Android submodule is not edited.
# -Wl,--build-id=none: drop the GNU build id (it embeds a hash of paths / timestamps).
# -ffile-prefix-map / -fdebug-prefix-map: rewrite source and debug prefixes to "." so two builds of
# the same tree in different folders compare equal. Roots are passed in OCR_REPRO_PREFIX_ROOTS
# (pipe-separated absolute paths, longest first).
add_link_options(-Wl,--build-id=none)
if(DEFINED OCR_REPRO_PREFIX_ROOTS)
  string(REPLACE "|" ";" _ocr_repro_roots "${OCR_REPRO_PREFIX_ROOTS}")
  foreach(root IN LISTS _ocr_repro_roots)
    if(root)
      add_compile_options("-ffile-prefix-map=${root}=." "-fdebug-prefix-map=${root}=.")
    endif()
  endforeach()
endif()
