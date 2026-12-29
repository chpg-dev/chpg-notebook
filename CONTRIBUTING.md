# Contributing

## Scrubbing Notebook Outputs

Please do not commit cell execution outputs to `.ipynb` files.

Install the git clean filter (referenced by `.gitattributes`):

```bash
git config filter.strip-notebook-output.clean \
  'jupyter nbconvert --ClearOutputPreprocessor.enabled=True --to=notebook --stdin --stdout --log-level=ERROR'
```

Or clear outputs manually before committing:

```bash
jupyter nbconvert --clear-output --inplace GettingStarted.ipynb
```

## Updating `pg` and `pgv` Submodules

Dependabot is configured in `.github/dependabot.yml` to open PRs automatically when `pg` or `pgv` receive new commits.

To update submodules manually:

```bash
git submodule update --remote --recursive
```

If you prefer SSH when pushing commits inside a submodule locally while keeping HTTPS pulls:

```bash
git config --global url."git@github.com:".pushInsteadOf "https://github.com/"
```

## Running the Test Suite

```bash
./postBuild
(cd pgv-display && ./gradlew test)
node scripts/test-browser.mjs
./scripts/smoke-test-docker.sh
```
