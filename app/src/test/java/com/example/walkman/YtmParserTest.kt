package com.example.walkman

import com.example.walkman.data.LrcParser
import com.example.walkman.data.StreamResolver
import com.example.walkman.data.Target
import com.example.walkman.data.Want
import com.example.walkman.data.YtmParser
import com.example.walkman.data.sized
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YtmParserTest {

    private fun parse(json: String) = JsonParser.parseString(json).asJsonObject

    private val listItemJson = """
        {"musicResponsiveListItemRenderer":{
          "flexColumns":[
            {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[
              {"text":"Blue in Green","navigationEndpoint":{"watchEndpoint":{"videoId":"dMk5O7UmeM4"}}}]}}},
            {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[
              {"text":"Miles Davis","navigationEndpoint":{"browseEndpoint":{"browseId":"UCaYmoI3vTSHa5kKDu7INwGg","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ARTIST"}}}}},
              {"text":" • "},
              {"text":"Kind of Blue","navigationEndpoint":{"browseEndpoint":{"browseId":"MPREb","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ALBUM"}}}}},
              {"text":" • "},
              {"text":"5:37"}
            ]}}}
          ],
          "fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"5:37"}]}}}],
          "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[
            {"url":"https://yt3.ggpht.com/abc=w60-h60-l90-rj","width":60,"height":60},
            {"url":"https://yt3.ggpht.com/abc=w544-h544-l90-rj","width":544,"height":544}
          ]}}}
        }}
    """.trimIndent()

    @Test
    fun listItemParsesTitleArtistsAlbumDuration() {
        val item = parse(listItemJson).getAsJsonObject("musicResponsiveListItemRenderer")
        val track = YtmParser.listItem(item)!!
        assertEquals("Blue in Green", track.title)
        assertEquals("dMk5O7UmeM4", track.id)
        assertEquals(listOf("Miles Davis"), track.artists.map { it.name })
        assertEquals("UCaYmoI3vTSHa5kKDu7INwGg", track.artists[0].id)
        assertEquals("Kind of Blue", track.album?.name)
        assertEquals(337, track.durationSec)
        assertEquals(2, track.thumbs.size)
    }

    @Test
    fun searchSongsPageReadsRows() {
        val json = """
            {"contents":{"tabbedSearchResultsRenderer":{"tabs":[
              {"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                {"musicShelfRenderer":{"contents":[$listItemJson]}}
              ]}}}}
            ]}}}
        """.trimIndent()
        val tracks = YtmParser.parseSearchTracks(parse(json))
        assertEquals(1, tracks.size)
        assertEquals("Blue in Green", tracks[0].title)
    }

    private fun twoRow(Kind: String, nav: String) = """
        {"musicTwoRowItemRenderer":{
          "title":{"runs":[{"text":"$Kind Title"}]},
          "subtitle":{"runs":[{"text":"Some Artist","navigationEndpoint":{"browseEndpoint":{"browseId":"UCx","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ARTIST"}}}}}]},
          "thumbnailRenderer":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://yt3.ggpht.com/x=w226-h226-l90-rj","width":226,"height":226}]}}},
          "navigationEndpoint":$nav
        }}
    """.trimIndent()

    @Test
    fun homeShelvesAndQuickPicks() {
        val albumNav = """{"browseEndpoint":{"browseId":"MPREalbum1","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ALBUM"}}}}"""
        val json = """
            {"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[
              {"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                {"musicCarouselShelfRenderer":{
                   "header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"Listen again"}]}}},
                   "contents":[${twoRow("Album", albumNav)}]
                }},
                {"musicCarouselShelfRenderer":{
                   "header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"Quick picks"}]}}},
                   "contents":[$listItemJson]
                }}
              ]}}}}
            ]}}}
        """.trimIndent()
        val shelves = YtmParser.parseHome(parse(json))
        assertEquals(2, shelves.size)
        assertEquals("Listen again", shelves[0].title)
        val card = shelves[0].cards.single()
        assertTrue(card.target is Target.Album)
        assertEquals("MPREalbum1", (card.target as Target.Album).id)
        val quick = YtmParser.quickPicks(shelves)
        assertEquals(listOf("Blue in Green"), quick.map { it.title })
    }

    @Test
    fun panelItemParsesByline() {
        val json = """
            {"videoId":"abc123","title":{"runs":[{"text":"Radio Song"}]},
             "longBylineText":{"runs":[
               {"text":"The Artist","navigationEndpoint":{"browseEndpoint":{"browseId":"UCa","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ARTIST"}}}}},
               {"text":" • "},
               {"text":"The Album","navigationEndpoint":{"browseEndpoint":{"browseId":"MPREx","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ALBUM"}}}}}
             ]},
             "lengthText":{"runs":[{"text":"3:05"}]},
             "thumbnails":[{"url":"https://yt3.ggpht.com/p=w60-h60-l90-rj","width":60,"height":60}]
            }
        """.trimIndent()
        val track = YtmParser.panelItem(parse(json))!!
        assertEquals("Radio Song", track.title)
        assertEquals(listOf("The Artist"), track.artists.map { it.name })
        assertEquals("The Album", track.album?.name)
        assertEquals(185, track.durationSec)
    }

    @Test
    fun lockupCardParsesSongTarget() {
        val json = """
            {"lockupViewModel":{
              "metadata":{"lockupMetadataViewModel":{
                "title":{"content":"Lockup Song"},
                "metadata":{"contentMetadataViewModel":{"metadataRows":[
                  {"metadataParts":[
                    {"text":{"content":"Lockup Artist","commandRuns":[
                      {"startIndex":0,"length":13,"onTap":{"innertubeCommand":{"browseEndpoint":{"browseId":"UClock","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ARTIST"}}}}}}
                    ]}}
                  ]}
                ]}}
              }},
              "rendererContext":{"commandContext":{"onTap":{"innertubeCommand":{
                "watchEndpoint":{"videoId":"lock1"}
              }}}},
              "contentImage":{"thumbnailViewModel":{"image":{"sources":[
                {"url":"https://yt3.ggpht.com/l=w544-h544-l90-rj","width":544,"height":544}
              ]}}}
            }}
        """.trimIndent()
        val card = YtmParser.lockupCard(parse(json).getAsJsonObject("lockupViewModel"))!!
        assertEquals("Lockup Song", card.title)
        assertTrue(card.target is Target.Song)
        val song = (card.target as Target.Song).track
        assertEquals("lock1", song.id)
        assertEquals(listOf("Lockup Artist"), song.artists.map { it.name })
    }

    @Test
    fun playlistCollectionReadsPlaylistShelf() {
        val json = """
            {"contents":{"twoColumnBrowseResultsRenderer":{
              "tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                {"musicResponsiveHeaderRenderer":{
                  "title":{"runs":[{"text":"My Mix"}]},
                  "subtitle":{"runs":[{"text":"Playlist • 2026"}]},
                  "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://yt3.ggpht.com/p=w544-h544-l90-rj","width":544,"height":544}]}}}
                }}
              ]}}}}],
              "secondaryContents":{"sectionListRenderer":{"contents":[
                {"musicPlaylistShelfRenderer":{"contents":[$listItemJson]}}
              ]}}
            }}}
        """.trimIndent()
        val page = YtmParser.parseCollection(parse(json), "VLPLx")
        assertEquals("My Mix", page.title)
        assertEquals(1, page.tracks.size)
        assertEquals("Blue in Green", page.tracks[0].title)
    }

    @Test
    fun signedInPlaylistReadsNestedEditableHeaderAndShelf() {
        // Shape of a signed-in browse of a private playlist (VLPL…): the header is nested
        // under musicEditablePlaylistDetailHeaderRenderer inside the tab's sections and the
        // songs are in secondaryContents.musicPlaylistShelfRenderer.
        val json = """
            {"contents":{"twoColumnBrowseResultsRenderer":{
              "tabs":[
                {"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                  {"musicEditablePlaylistDetailHeaderRenderer":{
                    "header":{"musicResponsiveHeaderRenderer":{
                      "title":{"runs":[{"text":"Mashups"}]},
                      "subtitle":{"runs":[{"text":"Playlist • Private • 2026"}]},
                      "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/vi/hm1s9IrmdV8/hqdefault.jpg","width":400,"height":225}]}}}
                    }}
                  }}
                ]}}}}
              ],
              "secondaryContents":{"sectionListRenderer":{"contents":[
                {"musicPlaylistShelfRenderer":{"contents":[$listItemJson]}}
              ]}}
            }}}
        """.trimIndent()
        val page = YtmParser.parseCollection(parse(json), "VLPLW_fhtyHBDTQ")
        assertEquals("Mashups", page.title)
        assertEquals("Playlist • Private • 2026", page.subtitle)
        assertEquals(1, page.thumbs.size)
        assertEquals(1, page.tracks.size)
        assertEquals("Blue in Green", page.tracks[0].title)
    }

    @Test
    fun homeSongRowCapturesPlaysAndShelfStrapline() {
        val song = """
            {"musicResponsiveListItemRenderer":{
              "flexColumns":[
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Choosin' Texas"}]}}},
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[
                  {"text":"Ella Langley"},
                  {"text":" • "},
                  {"text":"417M plays"}
                ]}}},
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[
                  {"text":"Dandelion","navigationEndpoint":{"browseEndpoint":{"browseId":"MPREd","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ALBUM"}}}}}
                ]}}}
              ],
              "playlistItemData":{"videoId":"homeSong1"},
              "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://yt3.ggpht.com/h=w60-h60-l90-rj","width":60,"height":60}]}}}
            }}
        """.trimIndent()
        val track = YtmParser.listItem(parse(song).getAsJsonObject("musicResponsiveListItemRenderer"))!!
        assertEquals(listOf("Ella Langley"), track.artists.map { it.name })
        assertEquals("417M plays", track.plays)
        assertEquals("Dandelion", track.album?.name)

        val json = """
            {"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[
              {"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                {"musicCarouselShelfRenderer":{
                   "header":{"musicCarouselShelfBasicHeaderRenderer":{
                     "title":{"runs":[{"text":"Throwbacks"}]},
                     "strapline":{"runs":[{"text":"CLASSICS FROM EVERY DECADE"}]}
                   }},
                   "contents":[$song]
                }}
              ]}}}}
            ]}}}
        """.trimIndent()
        val shelf = YtmParser.parseHome(parse(json)).single()
        assertEquals("Throwbacks", shelf.title)
        assertEquals("CLASSICS FROM EVERY DECADE", shelf.subtitle)
        assertEquals("417M plays", shelf.tracks[0].plays)
    }

    @Test
    fun streamPickPrefersOpusThenAac() {
        val json = """
            {"streamingData":{"adaptiveFormats":[
              {"itag":139,"url":"https://a/139?expire=2000000000","contentLength":"1126625","approxDurationMs":"182000","bitrate":50000},
              {"itag":251,"url":"https://a/251?expire=2000000000","contentLength":"2200000","approxDurationMs":"182000","averageBitrate":140000,"loudnessDb":1.5}
            ]}}
        """.trimIndent()
        val opus = StreamResolver.pickAudio(parse(json), "vid1", Want.PLAY)
        assertEquals(251, opus.itag)
        assertTrue(opus.opus)
        assertEquals(2200000L, opus.sizeBytes)
        assertEquals(2000000000L, opus.expiresAtSec)
        assertEquals(1.5f, opus.loudnessDb!!, 0.001f)
        val aac = StreamResolver.pickAudio(parse(json), "vid1", Want.AAC)
        assertEquals(139, aac.itag)
    }

    @Test
    fun originalAudioTrackWinsOverDub() {
        // acont=dubbed:lang=ar / acont=original:lang=en-US, as YouTube sends them.
        val dub = "Cg8KBWFjb250EgZkdWJiZWQKCgoEbGFuZxICYXI"
        val original = "ChEKBWFjb250EghvcmlnaW5hbAoNCgRsYW5nEgVlbi1VUw"
        assertTrue(StreamResolver.isOriginalTag(original))
        assertTrue(!StreamResolver.isOriginalTag(dub))
        val json = """
            {"streamingData":{"adaptiveFormats":[
              {"itag":251,"url":"https://a/dub","contentLength":"10","xtags":"$dub","audioTrack":{"id":"ar.3","audioIsDefault":true}},
              {"itag":251,"url":"https://a/orig","contentLength":"10","xtags":"$original","audioTrack":{"id":"en.4","audioIsDefault":false}}
            ]}}
        """.trimIndent()
        val picked = StreamResolver.pickAudio(parse(json), "vid", Want.PLAY)
        assertEquals("https://a/orig", picked.url)
    }

    @Test
    fun lrcParsesStampsAndOffset() {
        val lrc = """
            [ti:Test]
            [offset:+250]
            [00:01.00]First line
            [00:03.50][00:10.00]Repeated line
            [00:05.5]Half second
        """.trimIndent()
        val lines = LrcParser.parse(lrc)
        assertEquals(4, lines.size)
        assertEquals(1250L, lines[0].startMs)
        assertEquals("First line", lines[0].text)
        assertEquals(3750L, lines[1].startMs)
        assertEquals(5750L, lines[2].startMs)
        assertEquals(10250L, lines[3].startMs)
        assertEquals("Repeated line", lines[3].text)
    }

    @Test
    fun sizedKeepsSquareCropOnlyWhenRequested() {
        val base = "https://yt3.ggpht.com/abc"
        assertEquals("$base=w544-h544-p-l90-rj", sized("$base=w120-h120-p-l90-rj", 544))
        assertEquals("$base=w544-h544-l90-rj", sized("$base=w120-h120-l90-rj", 544))
        assertEquals("https://i.ytimg.com/vi/x/hq.jpg", sized("https://i.ytimg.com/vi/x/hq.jpg", 544))
    }

    @Test
    fun durationParsing() {
        assertEquals(337, YtmParser.parseDuration("5:37"))
        assertEquals(3723, YtmParser.parseDuration("1:02:03"))
        assertNull(YtmParser.parseDuration("abc"))
        assertTrue(YtmParser.looksLikeDuration("3:05"))
        assertTrue(!YtmParser.looksLikeDuration("2024"))
    }

    // -- library -------------------------------------------------------------

    private val SHELF = """
        {"musicShelfRenderer":{"contents":[
          {"musicResponsiveListItemRenderer":{"flexColumns":[
            {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Shuffle all"}]}}}
          ]}},
          $listItemJson
        ]}}
    """.trimIndent()

    private val libraryBrowse = """
        {"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[
          {"tabRenderer":{"content":{"sectionListRenderer":{"contents":[$SHELF]}}}}
        ]}}}
    """.trimIndent()

    @Test
    fun librarySongsSkipShuffleRow() {
        val tracks = YtmParser.parseLibrarySongs(parse(libraryBrowse))
        assertEquals(1, tracks.size)
        assertEquals("Blue in Green", tracks[0].title)
        assertEquals("dMk5O7UmeM4", tracks[0].id)
    }

    private fun cardJson(title: String, kind: String, id: String) = """
        {"musicTwoRowItemRenderer":{
          "title":{"runs":[{"text":"$title"}]},
          "subtitle":{"runs":[{"text":"Subtitle"}]},
          "thumbnailRenderer":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://yt3.ggpht.com/x=w226-h226-l90-rj","width":226,"height":226}]}}},
          "navigationEndpoint":{"browseEndpoint":{"browseId":"$id","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"$kind"}}}}
        }}
    """.trimIndent()

    @Test
    fun libraryGridCardsFromSavedPlaylists() {
        val grid = """
            {"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[
              {"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                {"gridRenderer":{"items":[
                  ${cardJson("Chill", "MUSIC_PAGE_TYPE_PLAYLIST", "VLPL1")},
                  ${cardJson("Saves", "MUSIC_PAGE_TYPE_PLAYLIST", "VLPL2")}
                ]}}
              ]}}}}
            ]}}}
        """.trimIndent()
        val cards = YtmParser.parseLibraryGrid(parse(grid))
        assertEquals(listOf("Chill", "Saves"), cards.map { it.title })
        assertTrue(cards[0].target is Target.Playlist)
        assertEquals("PL1", (cards[0].target as Target.Playlist).id)
    }

    @Test
    fun libraryGridCardsFromContinuationAnswer() {
        val grid = """
            {"continuationContents":{"sectionListContinuation":{"contents":[
              {"gridRenderer":{"items":[${cardJson("Album A", "MUSIC_PAGE_TYPE_ALBUM", "MPREa")}]}}
            ]}}}
        """.trimIndent()
        val cards = YtmParser.parseLibraryGrid(parse(grid))
        assertEquals(1, cards.size)
        assertTrue(cards[0].target is Target.Album)
    }

    @Test
    fun libraryListCardsFromSubscribedArtists() {
        val row = """
            {"musicResponsiveListItemRenderer":{
              "flexColumns":[
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Daft Punk"}]}}},
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist"}]}}}
              ],
              "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://yt3.ggpht.com/a=w120-h120-l90-rj","width":120,"height":120}]}}},
              "navigationEndpoint":{"browseEndpoint":{"browseId":"UCdaft","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ARTIST"}}}}
            }}
        """.trimIndent()
        val json = """
            {"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[
              {"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                {"musicShelfRenderer":{"contents":[$row]}}
              ]}}}}
            ]}}}
        """.trimIndent()
        val cards = YtmParser.parseLibraryListCards(parse(json))
        assertEquals(1, cards.size)
        assertEquals("Daft Punk", cards[0].title)
        assertTrue(cards[0].target is Target.Artist)
    }

    @Test
    fun librarySongsFallBackToPlaylistShelf() {
        val json = """
            {"contents":{"twoColumnBrowseResultsRenderer":{
              "secondaryContents":{"sectionListRenderer":{"contents":[
                {"musicPlaylistShelfRenderer":{"contents":[$listItemJson]}}
              ]}}
            }}}
        """.trimIndent()
        val tracks = YtmParser.parseLibrarySongs(parse(json))
        assertEquals(1, tracks.size)
        assertEquals("Blue in Green", tracks[0].title)
    }

    // -- home page: chips and continuation ----------------------------------

    @Test
    fun homePageReadsChipsShelvesAndContinuation() {
        val chip: (String, Boolean) -> String = { name, selected ->
            """
                {"chipCloudChipRenderer":{"text":{"runs":[{"text":"$name"}]},
                 "isSelected":$selected,
                 "navigationEndpoint":{"browseEndpoint":{"params":"$name-params"}},
                 "onDeselectedCommand":{"browseEndpoint":{"params":"$name-off"}}}}
            """.trimIndent()
        }
        val json = """
            {"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[
              {"tabRenderer":{"content":{"sectionListRenderer":{
                "header":{"chipCloudRenderer":{"chips":[
                  ${chip("Podcasts", false)},
                  ${chip("Focus", true)},
                  ${chip("Relax", false)}
                ]}},
                "contents":[
                  {"musicCarouselShelfRenderer":{
                    "header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"Listen again"}]}}},
                    "contents":[${cardJson("Mix", "MUSIC_PAGE_TYPE_PLAYLIST", "VLPL1")}]
                  }}
                ],
                "continuations":[{"nextContinuationData":{"continuation":"NEXT-TOKEN"}}]
              }}}}
            ]}}}
        """.trimIndent()
        val page = YtmParser.parseHomePage(parse(json))
        assertEquals(listOf("Focus", "Relax"), page.chips.map { it.title })
        assertTrue(page.chips[0].selected)
        assertEquals("Focus-off", page.chips[0].params)
        assertEquals("Relax-params", page.chips[1].params)
        assertEquals(1, page.shelves.size)
        assertEquals("Listen again", page.shelves[0].title)
        assertEquals("NEXT-TOKEN", page.continuation)
    }

    @Test
    fun homePageContinuationReadsShelvesAndNextToken() {
        val json = """
            {"continuationContents":{"sectionListContinuation":{
              "contents":[
                {"musicCarouselShelfRenderer":{
                  "header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"Mixed for you"}]}}},
                  "contents":[${cardJson("Daily", "MUSIC_PAGE_TYPE_PLAYLIST", "VLPL2")}]
                }}
              ],
              "continuations":[{"nextContinuationData":{"continuation":"PAGE-3"}}]
            }}}
        """.trimIndent()
        val page = YtmParser.parseHomePage(parse(json))
        assertEquals(listOf("Mixed for you"), page.shelves.map { it.title })
        assertTrue(page.chips.isEmpty())
        assertEquals("PAGE-3", page.continuation)
    }

    @Test
    fun communitySearchRowsBecomePlaylistCards() {
        val json = """
            {"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
              {"musicShelfRenderer":{"contents":[
                {"musicResponsiveListItemRenderer":{
                  "flexColumns":[
                    {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Lofi Beats"}]}}},
                    {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Mimi Lofi Chill"},{"text":" • "},{"text":"72K views"}]}}}
                  ],
                  "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/vi/x/hqdefault.jpg","width":226,"height":226}]}}},
                  "navigationEndpoint":{"browseEndpoint":{"browseId":"VLPLXIclLvfETS0","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_PLAYLIST"}}}}
                }}
              ]}}
            ]}}}}]}}}
        """.trimIndent()
        val cards = YtmParser.parseSearchCards(parse(json))
        assertEquals(1, cards.size)
        assertEquals("Lofi Beats", cards[0].title)
        assertTrue(cards[0].target is Target.Playlist)
        assertEquals("PLXIclLvfETS0", (cards[0].target as Target.Playlist).id)
    }

    @Test
    fun communityFilterUsesItsOwnParams() {
        // ytm-rs Filter::Community params; the regular Playlists filter differs.
        assertEquals(
            "EgeKAQQoAEABahIQAxAEEAkQDhAKEAUQERAQEBU%3D",
            com.example.walkman.data.SearchFilter.COMMUNITY.params
        )
        assertEquals(
            "EgeKAQQoADgBahIQAxAEEAkQDhAKEAUQERAQEBU%3D",
            com.example.walkman.data.SearchFilter.PLAYLISTS.params
        )
    }
}
