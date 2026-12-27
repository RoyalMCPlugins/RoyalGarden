# RoyalGarden

A private farming area for every [RoyalSkyblock](https://github.com/RoyalMCPlugins/RoyalSkyblock) profile, with plots to buy, clear and farm. It is an extension of RoyalSkyblock, not a plugin of its own.

- A Garden world per profile, built on the first visit
- Farm presets, your own or the bundled ones
- Crop Milestones, Garden Levels and Crop Upgrades
- Visitors who pay Copper for crops
- A Composter and pests

## Requirements

RoyalSkyblock 2026.52.5 and what it needs: an Advanced Slime Paper 26.2 or newer server on Java 25, and eco. Put the jar in `plugins/RoyalSkyblock/extensions/`.

## Documentation

[Setup, commands and configuration](https://royalmcplugins.github.io/plugins/royalgarden/)

Ready-made configs for other plugins are in [`examples/`](examples).

### Copper, pests and SkyMart

See [how to set them up](https://royalmcplugins.github.io/plugins/royalgarden/#copper-pests-and-skymart).

### Several servers, one database

See [Storage and several servers](https://royalmcplugins.github.io/plugins/royalgarden/storage#several-servers).

## Download

[GitHub releases](https://github.com/RoyalMCPlugins/RoyalGarden/releases)

## Building

Needs JDK 25, Maven and a [RoyalSkyblock jar in your local Maven repository](https://royalmcplugins.github.io/developers/skyblock-extensions#building-against-royalskyblock). Use the version you installed there. The jar is `target/RoyalGarden.jar`.

```bash
mvn clean package -Droyalskyblock.version=<version>
```

## License

[MIT](LICENSE)
